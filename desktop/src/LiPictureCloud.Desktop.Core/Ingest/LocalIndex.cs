using Microsoft.Data.Sqlite;

namespace LiPictureCloud.Desktop.Core.Ingest;

public record IndexCounts(int Ready, int Pending, int Failed);
public record IndexedContent(string Hash, string State, int Attempts, string? Error, long NextAttemptAt,
    long CapturedAt, string FileName, long? AssetId)
{
    public override string ToString() => State;
}

// One owner per account. Serialize short SQLite operations, never hold the lock during I/O to the platform.
public sealed class LocalIndex : IDisposable
{
    private readonly SqliteConnection connection;
    private readonly object sync = new();
    public event Action? Changed;

    public LocalIndex(string directory)
    {
        Directory.CreateDirectory(directory);
        connection = new(new SqliteConnectionStringBuilder
        {
            DataSource = Path.Combine(directory, "index.db"), Pooling = false
        }.ToString());
        try
        {
            connection.Open();
            connection.CreateCollation("NOCASE", StringComparer.OrdinalIgnoreCase.Compare);
            Exec("""
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS meta(key TEXT PRIMARY KEY, value TEXT NOT NULL);
                INSERT OR IGNORE INTO meta VALUES ('schemaVersion','1'),('scanRound','0');
                CREATE TABLE IF NOT EXISTS file(
                    path TEXT PRIMARY KEY COLLATE NOCASE, size INTEGER NOT NULL, mtime INTEGER NOT NULL,
                    hash TEXT NOT NULL, seen_scan INTEGER NOT NULL);
                CREATE INDEX IF NOT EXISTS idx_file_hash ON file(hash);
                CREATE TABLE IF NOT EXISTS content(
                    hash TEXT PRIMARY KEY, asset_id INTEGER, state TEXT NOT NULL,
                    attempts INTEGER NOT NULL DEFAULT 0, last_error TEXT, next_attempt_at INTEGER NOT NULL DEFAULT 0,
                    captured_at INTEGER NOT NULL, file_name TEXT NOT NULL, width INTEGER, height INTEGER, missing_since INTEGER);
                CREATE INDEX IF NOT EXISTS idx_queue ON content(state,captured_at DESC);
                UPDATE content SET state='pending' WHERE state='uploading';
                """);
        }
        catch { connection.Dispose(); throw; }
    }

    private SqliteCommand Command(string sql, params object?[] values)
    {
        var cmd = connection.CreateCommand();
        cmd.CommandText = sql;
        for (int i = 0; i < values.Length; i++) cmd.Parameters.AddWithValue("$" + i, values[i] ?? DBNull.Value);
        return cmd;
    }

    private int Exec(string sql, params object?[] values)
    {
        lock (sync)
        {
            using var cmd = Command(sql, values);
            return cmd.ExecuteNonQuery();
        }
    }

    private List<T> Query<T>(string sql, Func<SqliteDataReader,T> map, params object?[] values)
    {
        lock (sync)
        {
            using var cmd = Command(sql, values);
            using var rows = cmd.ExecuteReader();
            var result = new List<T>();
            while (rows.Read()) result.Add(map(rows));
            return result;
        }
    }

    public string? Meta(string key) => Query("SELECT value FROM meta WHERE key=$0", r => r.GetString(0), key).SingleOrDefault();
    public void SetMeta(string key, string value) => Exec("INSERT OR REPLACE INTO meta VALUES($0,$1)", key, value);
    public void SetSource(long id, string root, string status)
    {
        lock (sync)
        {
            using var tx = connection.BeginTransaction();
            if (Meta("sourceId") is string old && old != id.ToString(System.Globalization.CultureInfo.InvariantCulture))
                Exec("DELETE FROM file; DELETE FROM content; DELETE FROM meta WHERE key='quotaUntil';");
            Exec("INSERT OR REPLACE INTO meta VALUES ('sourceId',$0),('root',$1),('sourceStatus',$2)", id, root, status);
            tx.Commit();
        }
    }

    public long ScanRound => long.Parse(Meta("scanRound")!);
    public long StartScan()
    {
        Exec("UPDATE meta SET value=value+1 WHERE key='scanRound'");
        return ScanRound;
    }
    public void FinishScan(long round) => Exec("DELETE FROM file WHERE seen_scan<$0", round);
    public void RemovePath(string path) => Exec("DELETE FROM file WHERE path=$0", path);
    public bool Touch(string path, long size, long mtime, long round) =>
        Exec("UPDATE file SET seen_scan=$3 WHERE path=$0 AND size=$1 AND mtime=$2", path, size, mtime, round) != 0;

    public void Record(string path, long size, long mtime, string hash, long round, string? error = null)
    {
        int added;
        lock (sync)
        {
            using var tx = connection.BeginTransaction();
            Exec("INSERT OR REPLACE INTO file VALUES($0,$1,$2,$3,$4)", path, size, mtime, hash, round);
            added = Exec("""
                INSERT OR IGNORE INTO content(hash,state,captured_at,file_name,last_error)
                VALUES($0,$1,$2,$3,$4)
                """, hash, error == null ? "pending" : "failed", mtime, Path.GetFileName(path), error);
            tx.Commit();
        }
        if (added > 0) Changed?.Invoke();
    }

    public string? FileHash(string path) =>
        Query("SELECT hash FROM file WHERE path=$0", r => r.GetString(0), path).SingleOrDefault();
    public List<string> Paths(string hash) => Query("SELECT path FROM file WHERE hash=$0", r => r.GetString(0), hash);
    public IndexCounts Counts() => Query("""
        SELECT count(*) FILTER(WHERE state='ready'), count(*) FILTER(WHERE state IN ('pending','uploading')),
               count(*) FILTER(WHERE state='failed') FROM content
        """, r => new IndexCounts(r.GetInt32(0), r.GetInt32(1), r.GetInt32(2))).Single();

    private const string SelectContent = "SELECT hash,state,attempts,last_error,next_attempt_at,captured_at,file_name,asset_id FROM content ";
    private static IndexedContent ReadContent(SqliteDataReader r) => new(r.GetString(0), r.GetString(1),
        r.GetInt32(2), r.IsDBNull(3) ? null : r.GetString(3), r.GetInt64(4), r.GetInt64(5),
        r.GetString(6), r.IsDBNull(7) ? null : r.GetInt64(7));
    public IndexedContent? Find(string hash) => Query(SelectContent + "WHERE hash=$0", ReadContent, hash).SingleOrDefault();
    public IndexedContent? Claim(long now)
    {
        lock (sync)
        {
            var next = Query(SelectContent + """
                WHERE state='pending' AND next_attempt_at<=$0 ORDER BY captured_at DESC LIMIT 1
                """, ReadContent, now).SingleOrDefault();
            if (next != null) Exec("UPDATE content SET state='uploading' WHERE hash=$0", next.Hash);
            return next;
        }
    }

    public void Ready(string hash, long id, int? width = null, int? height = null)
    {
        Exec("UPDATE content SET state='ready',asset_id=$1,width=$2,height=$3,last_error=NULL WHERE hash=$0",
            hash, id, width, height);
        Changed?.Invoke();
    }

    public void Fail(string hash, string code, int attempts = 0)
    {
        Exec("UPDATE content SET state='failed',last_error=$1,attempts=$2 WHERE hash=$0", hash, code, attempts);
        Changed?.Invoke();
    }

    public List<string> PendingHashes() => Query(
        "SELECT hash FROM content WHERE state='pending' AND asset_id IS NULL", r => r.GetString(0));

    public void Requeue(IndexedContent item, long next, string? error = null, int? attempts = null)
    {
        Exec("UPDATE content SET state='pending',attempts=$1,last_error=$2,next_attempt_at=$3 WHERE hash=$0",
            item.Hash, attempts ?? item.Attempts, error, next);
        Changed?.Invoke();
    }

    public void DiscardOrphan(IndexedContent item)
    {
        if (Exec("""
            DELETE FROM content WHERE hash=$0 AND state='uploading' AND asset_id IS NULL
                AND NOT EXISTS(SELECT 1 FROM file WHERE hash=$0)
            """, item.Hash) == 0)
            Requeue(item, DateTimeOffset.UtcNow.ToUnixTimeSeconds() + 5);
        else Changed?.Invoke();
    }

    public int RetryFailed()
    {
        int count = Exec("""
            UPDATE content SET state='pending', attempts=0, last_error=NULL, next_attempt_at=0
            WHERE state='failed' AND last_error NOT IN ('BAD_UPLOAD','MODEL_REJECTED','TOO_LARGE','DECODE_ERROR')
            """);
        if (count > 0) Changed?.Invoke();
        return count;
    }

    public void Dispose() { lock (sync) connection.Dispose(); }
}
