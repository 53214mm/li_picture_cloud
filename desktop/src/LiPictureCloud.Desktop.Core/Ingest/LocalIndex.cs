using Microsoft.Data.Sqlite;

namespace LiPictureCloud.Desktop.Core.Ingest;

public sealed record LocalCopy(string Relative, long Size, long Mtime);
public sealed record LocalAsset(string Hash, List<LocalCopy> Copies);
public record IndexCounts(int Ready, int Pending, int Failed);
public enum ScanOutcome { Held, Removed }
public record IndexedContent(string Hash, string State, int Attempts, string? Error, long NextAttemptAt,
    long CapturedAt, string FileName, long? AssetId, long? MissingSince = null)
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
                UPDATE content SET state='pending',last_error='NETWORK_ERROR' WHERE state='uploading';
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
    public void RemoveMeta(string key) => Exec("DELETE FROM meta WHERE key=$0",key);
    public void SetSource(long id, string root, string status)
    {
        lock (sync)
        {
            using var tx = connection.BeginTransaction();
            if (Meta("sourceId") is string old && old != id.ToString(System.Globalization.CultureInfo.InvariantCulture))
                Exec("DELETE FROM file; DELETE FROM content; DELETE FROM meta WHERE key IN ('quotaUntil','massMissingRound','heldUntil','statusBeforeUnavailable','confirmDeferredSince');");
            Exec("INSERT OR REPLACE INTO meta VALUES ('sourceId',$0),('root',$1),('sourceStatus',$2)", id, root, status);
            tx.Commit();
        }
    }

    public long ScanRound => long.Parse(Meta("scanRound")!);
    public int FileCount => Query("SELECT count(*) FROM file", r => r.GetInt32(0)).Single();
    public long? HeldUntil => long.TryParse(Meta("heldUntil"), out var time) ? time : null;
    public List<string> Unseen(long round) => Query("SELECT path FROM file WHERE seen_scan<$0",r => r.GetString(0),round);
    public void Seen(string path, long round) => Exec("UPDATE file SET seen_scan=$1 WHERE path=$0",path,round);
    public long StartScan()
    {
        SetMeta("knownFiles", FileCount.ToString(System.Globalization.CultureInfo.InvariantCulture));
        Exec("UPDATE meta SET value=value+1 WHERE key='scanRound'");
        return ScanRound;
    }
    public ScanOutcome FinishScan(long round, long? now = null)
    {
        lock (sync)
        {
            using var tx = connection.BeginTransaction();
            var known = int.Parse(Meta("knownFiles")!);
            var missing = Query("SELECT count(*) FROM file WHERE seen_scan<$0",r => r.GetInt32(0),round).Single();
            var time = now ?? DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            if (known >= 20 && missing > known / 2 && (HeldUntil is not long due || time < due))
            {
                Exec("INSERT OR IGNORE INTO meta VALUES('massMissingRound',$0),('heldUntil',$1)",round,time+60);
                tx.Commit();
                return ScanOutcome.Held;
            }
            Exec("DELETE FROM file WHERE seen_scan<$0; DELETE FROM meta WHERE key IN ('massMissingRound','heldUntil')",round);
            tx.Commit();
            return ScanOutcome.Removed;
        }
    }
    public LocalAsset? FindReady(long assetId)
    {
        var rows = Query("""
            SELECT c.hash,f.path,f.size,f.mtime FROM content c JOIN file f ON c.hash=f.hash
            WHERE c.asset_id=$0 AND c.state='ready' ORDER BY f.path
            """, r => (Hash:r.GetString(0), Copy:new LocalCopy(r.GetString(1),r.GetInt64(2),r.GetInt64(3))), assetId);
        if (rows.Count == 0 || rows.Any(r => r.Hash != rows[0].Hash)) return null;
        return new(rows[0].Hash,rows.Select(r => r.Copy).ToList());
    }

    // Serialize the final handoff with content deletion, without holding SQLite during decoding.
    internal bool WhileReady(long id, string hash, string path, Action deliver)
    {
        lock (sync)
        {
            if (Find(hash) is not { State:"ready", AssetId:long current } || current != id || FileHash(path) != hash)
                return false;
            deliver();
            return true;
        }
    }

    // A negative timestamp cannot match FileInfo ticks. A duplicate request need not queue again.
    internal bool ForceRecheck(string relative,string hash) =>
        Exec("UPDATE file SET mtime=-1 WHERE path=$0 AND hash=$1 AND mtime<>-1",relative,hash) != 0;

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
            if (Exec("UPDATE content SET missing_since=NULL WHERE hash=$0 AND missing_since IS NOT NULL",hash) > 0
                && NextConfirmation == null)
                ClearConfirmationDeferral();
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

    public bool HasUntrackedReady => Query("""
        SELECT EXISTS(SELECT 1 FROM content WHERE state='ready' AND missing_since IS NULL
          AND NOT EXISTS(SELECT 1 FROM file WHERE file.hash=content.hash))
        """, r => r.GetBoolean(0)).Single();

    private const string DeferredSince = "confirmDeferredSince";
    private const int MaxDeferralSeconds = 10 * 60;
    public long? ConfirmationDeadline =>
        long.TryParse(Meta(DeferredSince), out long since) ? since + MaxDeferralSeconds : null;

    public void BeginConfirmationDeferral(long now) =>
        SetMeta(DeferredSince, now.ToString(System.Globalization.CultureInfo.InvariantCulture));

    public void ClearConfirmationDeferral() => RemoveMeta(DeferredSince);

    public long? NextConfirmation => Query("""
        SELECT missing_since+31 FROM content WHERE state='ready' AND missing_since IS NOT NULL
        ORDER BY missing_since LIMIT 1
        """, r => (long?)r.GetInt64(0)).SingleOrDefault();

    public bool HasUncertainOrphans => Query("""
        SELECT EXISTS(SELECT 1 FROM content WHERE state IN ('pending','failed')
            AND last_error IN ('NETWORK_ERROR','TIMEOUT')
            AND NOT EXISTS(SELECT 1 FROM file WHERE file.hash=content.hash))
        """, r => r.GetBoolean(0)).Single();

    public void DiscardAfterLookup(string hash) => Exec("""
        DELETE FROM content WHERE hash=$0 AND state IN ('pending','failed') AND asset_id IS NULL
            AND NOT EXISTS(SELECT 1 FROM file WHERE hash=$0)
        """, hash);

    public int MarkMissing(long now)
    {
        int tracked, dropped;
        lock (sync)
        {
            using var tx = connection.BeginTransaction();
            dropped = Exec("""
                DELETE FROM content WHERE state IN ('pending','failed') AND asset_id IS NULL
                AND COALESCE(last_error,'') NOT IN ('NETWORK_ERROR','TIMEOUT')
                AND NOT EXISTS (SELECT 1 FROM file WHERE file.hash=content.hash)
                """);
            tracked = Exec("""
                UPDATE content SET missing_since=$0 WHERE state='ready' AND asset_id IS NOT NULL
                AND missing_since IS NULL AND NOT EXISTS (SELECT 1 FROM file WHERE file.hash=content.hash)
                """,now);
            tx.Commit();
        }
        if (dropped + tracked > 0) Changed?.Invoke();
        return tracked;
    }

    public int ConfirmMissing(long scanStartedAt)
    {
        int count = Exec("""
            UPDATE content SET state='deleting', attempts=0, next_attempt_at=0
            WHERE state='ready' AND asset_id IS NOT NULL AND missing_since<=$0
            AND NOT EXISTS (SELECT 1 FROM file WHERE file.hash=content.hash)
            """,scanStartedAt-30);
        if (count > 0) Changed?.Invoke();
        return count;
    }

    public IndexedContent? ClaimDeletion(long now) => Query(SelectContent + """
        WHERE state='deleting' AND next_attempt_at<=$0 ORDER BY missing_since,hash LIMIT 1
        """,ReadContent,now).SingleOrDefault();

    public void DeletionFailed(string hash,long next) =>
        Exec("UPDATE content SET attempts=attempts+1,next_attempt_at=$1 WHERE hash=$0 AND state='deleting'",hash,next);

    public void Deleted(string hash)
    {
        lock (sync)
        {
            using var tx = connection.BeginTransaction();
            RemoveMeta("thumb:"+hash);
            var path = Paths(hash).FirstOrDefault();
            if (path == null) Exec("DELETE FROM content WHERE hash=$0 AND state='deleting'",hash);
            else Exec("""
                UPDATE content SET state='pending',asset_id=NULL,attempts=0,next_attempt_at=0,last_error=NULL,
                missing_since=NULL,file_name=$1,captured_at=(SELECT mtime FROM file WHERE path=$2)
                WHERE hash=$0 AND state='deleting'
                """,hash,Path.GetFileName(path),path);
            tx.Commit();
        }
        Changed?.Invoke();
    }

    private const string SelectContent = "SELECT hash,state,attempts,last_error,next_attempt_at,captured_at,file_name,asset_id,missing_since FROM content ";
    private static IndexedContent ReadContent(SqliteDataReader r) => new(r.GetString(0), r.GetString(1),
        r.GetInt32(2), r.IsDBNull(3) ? null : r.GetString(3), r.GetInt64(4), r.GetInt64(5),
        r.GetString(6), r.IsDBNull(7) ? null : r.GetInt64(7), r.IsDBNull(8) ? null : r.GetInt64(8));
    public IndexedContent? Find(string hash) => Query(SelectContent + "WHERE hash=$0", ReadContent, hash).SingleOrDefault();
    public IndexedContent? Claim(long now)
    {
        lock (sync)
        {
            var next = Query(SelectContent + """
                WHERE state='pending' AND next_attempt_at<=$0
                AND EXISTS(SELECT 1 FROM file WHERE file.hash=content.hash)
                ORDER BY captured_at DESC LIMIT 1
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
        """
        SELECT hash FROM content WHERE asset_id IS NULL AND (state='pending' OR
            (state='failed' AND last_error IN ('NETWORK_ERROR','TIMEOUT')
             AND NOT EXISTS(SELECT 1 FROM file WHERE file.hash=content.hash)))
        """, r => r.GetString(0));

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

    // Lost upload replies without a surviving copy belong to PendingHashes, not manual retries.
    private const string FailedWithFile = """
        state='failed' AND EXISTS (SELECT 1 FROM file WHERE file.hash=content.hash)
        """;
    private const string Retryable = "last_error NOT IN ('BAD_UPLOAD','MODEL_REJECTED','TOO_LARGE','DECODE_ERROR')";

    public FailureList ListFailures()
    {
        (int Total, int Retryable) counts;
        List<(string Path, string Code, bool Retryable)> rows;
        lock (sync)
        {
            using var snapshot = connection.BeginTransaction(deferred: true);
            counts = Query($"""
                SELECT count(*), count(*) FILTER(WHERE {Retryable}) FROM content WHERE {FailedWithFile}
                """, r => (r.GetInt32(0), r.GetInt32(1))).Single();
            rows = Query($"""
                SELECT (SELECT min(path) FROM file WHERE file.hash=content.hash), last_error, {Retryable}
                FROM content WHERE {FailedWithFile} ORDER BY captured_at DESC, hash LIMIT 200
                """, r => (r.GetString(0), r.GetString(1), r.GetBoolean(2)));
            snapshot.Commit();
        }
        return FailureList.Create(counts.Total, counts.Retryable, rows);
    }

    public int RetryFailed()
    {
        int count = Exec($"""
            UPDATE content SET state='pending', attempts=0, last_error=NULL, next_attempt_at=0
            WHERE {FailedWithFile} AND {Retryable}
            """);
        if (count > 0) Changed?.Invoke();
        return count;
    }

    public void Dispose() { lock (sync) connection.Dispose(); }
}
