package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.device.*;
import com.li.lipicturecloud.application.keep.*;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.keep.*;
import com.li.lipicturecloud.infrastructure.persistence.device.MybatisDeviceRepository;
import com.li.lipicturecloud.infrastructure.persistence.recall.MybatisAssetRepository;
import com.li.lipicturecloud.mapper.*;
import com.li.lipicturecloud.model.entity.Picture;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.li.lipicturecloud.application.keep.KeepOps.Outcome.*;

@EnabledIfEnvironmentVariable(named="KEEP_IT_WRITE_MYSQL_URL",matches=".+")
class KeepMySqlConcurrencyTest {
    static JdbcTemplate db,vectors;
    static SqlSessionTemplate session;
    static DataSourceTransactionManager manager;
    static TransactionTemplate tx;
    static KeepRepository rows;
    static MybatisDeviceRepository devices;
    static MybatisAssetRepository assets;
    static PgKeepIndex pg;
    final long user=IdWorker.getId(), asset=IdWorker.getId(), device=IdWorker.getId(), other=IdWorker.getId();
    final DesktopContext who=new DesktopContext(user,device);
    final DesktopContext second=new DesktopContext(user,other);
    final Instant now=Instant.parse("2026-12-19T15:59:59Z");
    final Clock clock=mock(Clock.class);
    final RecallSearchStore searches=mock(RecallSearchStore.class);
    final KeepCleanupQueue queue=spy(new MybatisKeepCleanupQueue(db,clock));
    final KeepIndex index=spy(pg);
    final AtomicInteger calls=new AtomicInteger();
    volatile Runnable embedding=()->{};
    KeepService service;
    KeepOps ops;
    KeepOp op;

    @BeforeAll static void setup() throws Exception {
        var mysql=PgKeepIndexTest.isolated("WRITE_MYSQL","mysql");
        var pool=PgKeepIndexTest.isolated("WRITE_PG","postgresql");
        db=new JdbcTemplate(mysql);
        vectors=new JdbcTemplate(pool);
        KeepChangelogTest.migrate(mysql,KeepChangelogTest.MYSQL,false);
        String change="db/changelog/changes/2026-12-19-keep-op.xml";
        KeepChangelogTest.migrate(mysql,change,false);
        KeepChangelogTest.migrate(mysql,change,true);
        assertThat(db.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_schema=database() AND table_name LIKE 'keep_%'",Integer.class)).isZero();
        KeepChangelogTest.migrate(mysql,change,false);
        KeepChangelogTest.migrate(mysql,change,false);
        KeepChangelogTest.migrate(pool,KeepChangelogTest.PG,false);
        pg=new PgKeepIndex(pool);
        manager=new DataSourceTransactionManager(mysql);
        tx=new TransactionTemplate(manager);
        var config=new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(false);
        for (var type: List.<Class<?>>of(KeepMapper.class,KeepOpMapper.class,AssetMapper.class,
                AssetSegmentMapper.class,DeviceMapper.class,AssetSourceMapper.class)) config.addMapper(type);
        var factory=new MybatisSqlSessionFactoryBean();
        var original=KeepDatabaseFixture.existingGenerator();
        // addMapper has already registered a GlobalConfig for this configuration.
        factory.setGlobalConfig(com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils.getGlobalConfig(config)
                .setIdentifierGenerator(original));
        factory.setDataSource(mysql);
        factory.setConfiguration(config);
        session=new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        assertThat(KeepDatabaseFixture.existingGenerator()).isSameAs(original);
        rows=new MybatisKeepRepository(session.getMapper(KeepMapper.class));
        devices=new MybatisDeviceRepository(session.getMapper(DeviceMapper.class),session.getMapper(AssetSourceMapper.class),db);
        assets=new MybatisAssetRepository(session.getMapper(AssetMapper.class),session.getMapper(AssetSegmentMapper.class),
                new ObjectMapper(),Clock.systemUTC());
    }

    @BeforeEach void init() {
        when(clock.instant()).thenReturn(now);
        ops=new MybatisKeepOps(session.getMapper(KeepOpMapper.class),manager,clock,300);
        op=KeepOp.start(user,clock);
        for(long d:List.of(device,other)) db.update("INSERT INTO device(id,userId,name,tokenHash,status) VALUES(?,?,'fixture',?,'ACTIVE')",
                d,user,DeviceTokens.sha256Hex(UUID.randomUUID().toString()));
        var pictures=mock(PictureMapper.class);
        Picture p=new Picture();p.setId(asset);p.setSpaceId(user);
        when(pictures.selectByIds(anyCollection())).thenReturn(List.of(p));
        var visibility=new RecallVisibility(assets,pictures,null,devices::liveSources);
        var visible=new KeepAssets(assets,u->new RecallScope(u,List.of(user)),visibility);
        service=new KeepService(rows,assets,visible,new DesktopCaller(devices),searches,mock(KeepHits.class),ops,
                queue,mock(KeepCleaner.class),input->{
                    calls.incrementAndGet();
                    embedding.run();
                    float[] v=new float[1024];v[0]=1;
                    return List.of(v);
                },index,manager,clock);
    }

    void seed(String source) {
        boolean cloud=source.equals("cloud");
        if(!cloud) db.update("INSERT INTO asset_source(id,userId,deviceId,folderPath,status) VALUES(?,?,?,'fixture','PAUSED')",
                asset,user,source.equals("same")?device:other);
        db.update("INSERT INTO asset(id,kind,origin,ownerUserId,spaceId,pictureId,sourceId,capturedAt,status) VALUES(?,'IMAGE',?,?,?,?,?,CURRENT_TIMESTAMP,'READY')",
                asset,cloud?"CLOUD":"DEVICE",user,cloud?user:null,cloud?asset:null,cloud?null:asset);
        db.update("INSERT INTO asset_segment(id,assetId,pageNo,model,promptVersion) VALUES(?,?,1,'m','v')",asset,asset);
        when(searches.find("s")).thenReturn(Optional.of(new RecallSearch("s",user,"q",now,RecallSearch.View.ONE,
                List.of(asset),Map.of(),Map.of(asset,asset),0)));
    }

    long put(DesktopContext context,long rev) {
        return Long.parseLong(service.keep(context,asset,"s",NoteChange.absent(),
                rev==0?OptionalLong.empty():OptionalLong.of(rev)).rev());
    }
    int status(Runnable work) {
        try { work.run();return 200; }
        catch(KeepApiException e) { return e.getStatus(); }
    }
    int used() {
        return db.queryForObject("SELECT COALESCE(SUM(used),0) FROM keep_quota_day WHERE userId=?",Integer.class,user);
    }
    int indexed() { return vectors.queryForObject("SELECT count(*) FROM recall_keep_index WHERE user_id=?",Integer.class,user); }
    void checkCurrent() {
        var k=rows.find(user,asset).orElseThrow();
        var key=new KeepRow(k.id(),k.rev());
        assertThat(pg.existing(List.of(key))).containsExactly(key);
    }
    static void await(CountDownLatch latch) {
        try { assertThat(latch.await(15,TimeUnit.SECONDS)).isTrue(); }
        catch(InterruptedException e) { Thread.currentThread().interrupt();throw new AssertionError(e); }
    }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void at299TwoDevicesOnlyOneMore(boolean commit) throws Exception {
        seed("cloud");
        db.update("INSERT INTO keep_quota_day(userId,quotaDay,used) VALUES(?,?,299)",user,op.day());
        var entered=new CountDownLatch(1);var resume=new CountDownLatch(1);
        embedding=()->{entered.countDown();await(resume);if(!commit)throw new IllegalStateException();};
        try(var pool=Executors.newSingleThreadExecutor()) {
            var first=pool.submit(()->status(()->put(who,0)));
            try {
                await(entered);
                assertThat(status(()->put(second,0))).isEqualTo(503);
                assertThat(calls).hasValue(1);
            } finally { resume.countDown(); }
            assertThat(first.get()).isEqualTo(commit?200:503);
            embedding=()->{};
            if(!commit) put(second,0);
            assertThat(used()).isEqualTo(300);
            long rev=rows.find(user,asset).orElseThrow().rev();
            assertThat(status(()->put(second,rev))).isEqualTo(429);
            assertThat(calls).hasValue(commit?1:2);
            checkCurrent();
        }
    }

    @Test void firstOperationsOfDayNoDeadlock() throws Exception {
        var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->{await(gate);ops.reserve(op);});
            var b=pool.submit(()->{await(gate);ops.reserve(KeepOp.start(user,clock));});
            gate.countDown();a.get();b.get();
        }
        assertThat(db.queryForObject("SELECT count(*) FROM keep_op WHERE userId=?",Integer.class,user)).isEqualTo(2);
    }

    @Test void holdExpiresWhileWaitingForDayLock() {
        ops.reserve(op);
        try(var pool=Executors.newSingleThreadExecutor()) {
            var started=new CountDownLatch(1);
            var result=tx.execute(s->{
                db.queryForObject("SELECT used FROM keep_quota_day WHERE userId=? FOR UPDATE",Integer.class,user);
                var future=pool.submit(()->status(()->tx.executeWithoutResult(t->{started.countDown();ops.settle(op);})));
                await(started);
                assertThatThrownBy(()->future.get(200,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                when(clock.instant()).thenReturn(now.plusSeconds(301));
                return future;
            });
            assertThat(result).succeedsWithin(Duration.ofSeconds(10)).isEqualTo(503);
            assertThat(used()).isZero();
        }
    }
    @Test void settleUsesOriginalShanghaiDayAcrossMidnight() {
        seed("cloud");
        embedding=()->when(clock.instant()).thenReturn(now.plusSeconds(2));
        put(who,0);
        assertThat(db.queryForObject("SELECT used FROM keep_quota_day WHERE userId=? AND quotaDay=?",Integer.class,
                user,LocalDate.of(2026,12,19))).isOne();
        assertThat(db.queryForObject("SELECT count(*) FROM keep_op WHERE userId=? AND quotaDay=? AND status='DONE'",
                Integer.class,user,LocalDate.of(2026,12,19))).isOne();
        put(second,rows.find(user,asset).orElseThrow().rev());
        assertThat(db.queryForObject("SELECT used FROM keep_quota_day WHERE userId=? AND quotaDay=?",Integer.class,
                user,LocalDate.of(2026,12,20))).isOne();
    }
    @ParameterizedTest @ValueSource(strings={"commit","rollback","kill"})
    void committedWaitsForOpenTransaction(String result) throws Exception {
        ops.reserve(op);
        try(var pool=Executors.newSingleThreadExecutor()) {
            var started=new CountDownLatch(1);
            var transaction=manager.getTransaction(null);
            Future<KeepOps.Outcome> f;
            try {
                ops.settle(op);
                f=pool.submit(()->{started.countDown();return ops.outcome(op);});
                await(started);
                assertThatThrownBy(()->f.get(200,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                if(result.equals("kill")) {
                    long connection=db.queryForObject("SELECT CONNECTION_ID()",Long.class);
                    try(var own=db.getDataSource().getConnection();var stmt=own.createStatement()) {
                        stmt.execute("KILL CONNECTION "+connection);
                    }
                }
            } finally {
                if(result.equals("commit")) manager.commit(transaction);
                else if(result.equals("kill")) catchThrowable(()->manager.rollback(transaction));
                else manager.rollback(transaction);
            }
            assertThat(f.get(10,TimeUnit.SECONDS)).isEqualTo(result.equals("commit")?COMMITTED:ROLLED_BACK);
            assertThat(used()).isEqualTo(result.equals("commit")?1:0);
            if(result.equals("commit")) {
                ops.release(op);
                assertThat(ops.outcome(op)).isEqualTo(COMMITTED);
            }
        }
    }

    @ParameterizedTest @CsvSource({"cloud,put","same,put","other,put","cloud,edit","same,edit","other,edit","cloud,cancel","same,cancel","other,cancel"})
    void writerHoldsInitiatingDeviceUntilCommit(String source,String action) {
        seed(source);
        long rev=action.equals("put")?0:put(who,0);
        var checked=new AtomicBoolean();
        Runnable check=()->{
            try(var pool=Executors.newSingleThreadExecutor()) {
                var blocked=pool.submit(()->tx.execute(s->{
                    db.execute("SET SESSION innodb_lock_wait_timeout=1");
                    try { db.update("UPDATE device SET status='REVOKED' WHERE id=?",device);return 0; }
                    catch(DataAccessException e) { return ((SQLException)e.getMostSpecificCause()).getErrorCode(); }
                }));
                assertThat(blocked).succeedsWithin(Duration.ofSeconds(8)).isEqualTo(1205);
                checked.set(true);
            }
        };
        if(action.equals("cancel")) doAnswer(i->{check.run();return i.callRealMethod();}).when(queue).add(any());
        else doAnswer(i->{check.run();return i.callRealMethod();}).when(index).add(anyLong(),anyLong(),anyLong(),any(),any());
        switch (action) {
            case "put" -> put(who,0);
            case "edit" -> service.editNote(who,asset,"e",rev);
            default -> service.unkeep(who,asset,rev);
        }
        assertThat(checked).isTrue();
        db.update("UPDATE device SET status='REVOKED' WHERE id=?",device);
        assertThat(status(()->service.unkeep(who,asset,rev))).isEqualTo(404);
        if(!action.equals("cancel")) checkCurrent();
        else assertThat(rows.find(user,asset)).isEmpty();
    }
    @ParameterizedTest @ValueSource(strings={"cloud","same","other"})
    void revokedBeforeWrite(String source) {
        seed(source);
        long rev=put(who,0);
        embedding=()->db.update("UPDATE device SET status='REVOKED' WHERE id=?",device);
        assertThat(status(()->put(who,rev))).isEqualTo(404);
        assertThat(status(()->service.editNote(who,asset,"stale",rev))).isEqualTo(404);
        assertThat(status(()->service.unkeep(who,asset,rev))).isEqualTo(404);
        assertThat(used()).isOne();assertThat(indexed()).isOne();checkCurrent();
    }
    @ParameterizedTest @CsvSource({"first,true","first,false","edit,true","edit,false","cancel,true","cancel,false","replace,true","replace,false"})
    void keepRacesWithAnotherWriter(String action,boolean keepFirst) throws Exception {
        seed("cloud");
        long initial=action.equals("first")?0:put(who,0);
        var entered=new CountDownLatch(1);var resume=new CountDownLatch(1);
        var once=new AtomicBoolean();
        embedding=()->{if(once.compareAndSet(false,true)){entered.countDown();await(resume);}};
        Runnable keep=()->put(who,initial);
        Runnable otherAction=()->{
            switch (action) {
                case "first" -> put(second,0);
                case "edit" -> service.editNote(second,asset,"edit",initial);
                case "cancel" -> service.unkeep(second,asset,initial);
                case "replace" -> tx.executeWithoutResult(s->{
                    assertThat(assets.lockReadyImage(asset)).isTrue();
                    db.update("UPDATE asset_segment SET id=? WHERE assetId=?",IdWorker.getId(),asset);
                    queue.add(rows.deleteByAssets(List.of(asset)));
                });
            }
        };
        if(keepFirst && Set.of("cancel","replace").contains(action)) {
            embedding=()->{};
            long keepId=rows.find(user,asset).orElseThrow().id();
            // Pause just before PG insert with the first writer's MySQL transaction still open.
            var locked=new CountDownLatch(1);
            var release=new CountDownLatch(1);
            doAnswer(i->{locked.countDown();await(release);return i.callRealMethod();})
                    .when(index).add(anyLong(),anyLong(),anyLong(),any(),any());
            try (var pool=Executors.newFixedThreadPool(2)) {
                var first=pool.submit(()->put(who,initial));
                var started=new CountDownLatch(1);
                Future<Integer> contender;
                try {
                    await(locked);
                    contender=pool.submit(()->{
                        String table=action.equals("cancel")?"asset_keep":"asset";
                        long id=action.equals("cancel")?keepId:asset;
                        // MySQL NOWAIT verifies the precise row is locked, independently of scheduling.
                        assertThatThrownBy(()->tx.executeWithoutResult(s ->
                                db.queryForObject("SELECT id FROM "+table+" WHERE id=? FOR UPDATE NOWAIT",Long.class,id)))
                                .isInstanceOfSatisfying(DataAccessException.class,e ->
                                        assertThat(((SQLException)e.getMostSpecificCause()).getErrorCode()).isEqualTo(3572));
                        started.countDown();
                        return status(otherAction);
                    });
                    await(started);
                    assertThatThrownBy(()->contender.get(250,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                } finally { release.countDown(); }
                long saved=first.get(10,TimeUnit.SECONDS);
                assertThat(contender.get(10,TimeUnit.SECONDS)).isEqualTo(action.equals("cancel")?409:200);
                if (action.equals("cancel")) assertThat(rows.find(user,asset).orElseThrow().rev()).isEqualTo(saved);
                else assertThat(queue.due(now.plusSeconds(1),500)).extracting(KeepRow::rev).contains(saved);
            }
        } else try(var pool=Executors.newSingleThreadExecutor()) {
            var delayed=pool.submit(()->status(keepFirst?otherAction:keep));
            try {
                await(entered);
                assertThat(status(keepFirst?keep:otherAction)).isEqualTo(200);
            } finally {resume.countDown();}
            assertThat(delayed.get()).isEqualTo(action.equals("replace")?404:409);
        }
        if(action.equals("replace") || action.equals("cancel")&&!keepFirst) assertThat(rows.find(user,asset)).isEmpty();
        else checkCurrent();
        assertThat(indexed()).isEqualTo(used());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void actualReplacementAndLateKeep(boolean writeLocked) throws Exception {
        seed("cloud");
        long initial = put(who, 0);
        var before = rows.find(user, asset).orElseThrow();
        var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("cascade", new KeepCascade(rows, queue, beans.getBeanProvider(KeepCleaner.class)));
        var cloud = new MybatisAssetRepository(session.getMapper(AssetMapper.class),
                session.getMapper(AssetSegmentMapper.class), new ObjectMapper(), clock,
                beans.getBeanProvider(com.li.lipicturecloud.domain.recall.AssetContentListener.class));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        if (writeLocked) {
            doAnswer(i -> { entered.countDown(); await(release); return i.callRealMethod(); })
                    .when(index).add(anyLong(), anyLong(), anyLong(), any(), any());
        } else {
            embedding = () -> { entered.countDown(); await(release); };
        }
        try (var pool = Executors.newFixedThreadPool(2)) {
            var pending = pool.submit(() -> status(() -> put(who, initial)));
            Future<?> replacement;
            var started = new CountDownLatch(1);
            try {
                await(entered);
                replacement = pool.submit(() -> {
                    if (writeLocked) {
                        assertThatThrownBy(() -> tx.executeWithoutResult(s -> db.queryForObject(
                                "SELECT id FROM asset WHERE id=? FOR UPDATE NOWAIT", Long.class, asset)))
                                .isInstanceOfSatisfying(DataAccessException.class, e ->
                                        assertThat(((SQLException)e.getMostSpecificCause()).getErrorCode()).isEqualTo(3572));
                    }
                    started.countDown();
                    tx.executeWithoutResult(s -> {
                        var change = cloud.upsertCloudPending(asset, user, user, now, 80, 60);
                        assertThat(change.assetId()).isEqualTo(asset);
                        assertThat(change.removedSegmentIds()).containsExactly(asset);
                    });
                });
                await(started);
                if (writeLocked) {
                    assertThatThrownBy(() -> replacement.get(250, TimeUnit.MILLISECONDS))
                            .isInstanceOf(TimeoutException.class);
                } else {
                    replacement.get(10, TimeUnit.SECONDS);
                }
            } finally { release.countDown(); }
            assertThat(pending.get(10, TimeUnit.SECONDS)).isEqualTo(writeLocked ? 200 : 404);
            replacement.get(10, TimeUnit.SECONDS);
        }
        assertThat(rows.find(user, asset)).isEmpty();
        assertThat(assets.findById(asset).orElseThrow().status().name()).isEqualTo("PENDING");
        assertThat(assets.findSegment(asset, 1)).isEmpty();
        assertThat(used()).isEqualTo(writeLocked ? 2 : 1);
        assertThat(indexed()).isEqualTo(used());
        var stale = db.queryForList("SELECT rev FROM keep_cleanup WHERE keepId=?", Long.class, before.id());
        assertThat(stale).hasSize(used()).contains(initial);
    }

    // Limit this job to our own keys. Other tests share the isolated schema.
    KeepRepository repairRows() {
        var scoped = mock(KeepRepository.class, org.mockito.AdditionalAnswers.delegatesTo(rows));
        doReturn(List.of()).when(scoped).withoutAsset(anyInt());
        doAnswer(i -> rows.find(user,asset).stream().filter(k -> k.id()>i.<Long>getArgument(0)).toList())
                .when(scoped).page(anyLong(),anyInt());
        return scoped;
    }

    boolean repair(KeepRepository scoped, KeepIndex target, RecallEmbedder model) {
        var store = new JdbcKeepRepairStore(db);
        try (var job = new KeepRepairJob(scoped,queue,store,target,model,manager,clock,50,Duration.ZERO)) {
            return job.runOnce();
        }
    }

    void assertKeepLocked(long id) {
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> db.queryForObject(
                "SELECT id FROM asset_keep WHERE id=? FOR UPDATE NOWAIT", Long.class,id)))
                .isInstanceOfSatisfying(DataAccessException.class, e ->
                        assertThat(((SQLException)e.getMostSpecificCause()).getErrorCode()).isEqualTo(3572));
    }

    @ParameterizedTest @CsvSource({"false,true","false,false","true,true","true,false"})
    void sweepVsFirstKeepOrEdit(boolean edit,boolean commit) throws Exception {
        seed("cloud");
        long oldRev = edit ? put(who,0) : 0;
        var written = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var locking = new CountDownLatch(1);
        var key = new AtomicReference<KeepRow>();
        doAnswer(i -> {
            var n = i.callRealMethod();
            key.set(new KeepRow(i.getArgument(0),i.getArgument(1)));
            written.countDown();
            await(resume);
            if (!commit) throw new IllegalStateException();
            return n;
        }).when(index).add(anyLong(),anyLong(),anyLong(),any(),any());
        var scoped = repairRows();
        doAnswer(i -> { locking.countDown(); return rows.lockRev(i.getArgument(0)); })
                .when(scoped).lockRev(anyLong());
        var target = spy(pg);
        doAnswer(i -> {
            assertThat(pg.existing(List.of(key.get()))).containsExactly(key.get());
            return List.of(key.get());
        }).when(target).pageOlderThan(isNull(),eq(500),eq(Duration.ZERO));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var pending = pool.submit(() -> status(() -> {
                if (edit) service.editNote(who,asset,"updated",oldRev);
                else put(who,0);
            }));
            Future<Boolean> sweep;
            try {
                await(written);
                assertKeepLocked(key.get().keepId());
                sweep = pool.submit(() -> repair(scoped,target,unused -> {throw new AssertionError();}));
                await(locking);
                assertThatThrownBy(() -> sweep.get(200,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            } finally { resume.countDown(); }
            assertThat(pending.get()).isEqualTo(commit ? 200 : 503);
            assertThat(sweep.get()).isTrue();
        }
        assertThat(pg.existing(List.of(key.get())).contains(key.get())).isEqualTo(commit);
        if (commit || edit) {
            checkCurrent();
            var k = rows.find(user,asset).orElseThrow();
            assertThat(k.rev()).isEqualTo(commit ? key.get().rev() : oldRev);
            assertThat(k.note()).isEqualTo(edit && commit ? "updated" : null);
        } else assertThat(rows.find(user,asset)).isEmpty();
    }

    @ParameterizedTest @CsvSource({"true,true","true,false","false,true","false,false"})
    void rebuildVsDeleteOrEdit(boolean delete,boolean repairFirst) throws Exception {
        seed("cloud");
        long rev = put(who,0);
        var k = rows.find(user,asset).orElseThrow();
        assertThat(pg.remove(k.id(),rev)).isOne();
        var scoped = repairRows();
        var target = spy(pg);
        doReturn(List.of()).when(target).pageOlderThan(any(),anyInt(),any());
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        RecallEmbedder model = input -> {
            if (!repairFirst) { entered.countDown(); await(resume); }
            float[] vec = new float[1024]; vec[0]=1;
            return List.of(vec);
        };
        doAnswer(i -> { entered.countDown(); await(resume); return i.callRealMethod(); })
                .when(target).add(anyLong(),anyLong(),anyLong(),any(),any());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var rebuilding = pool.submit(() -> repair(scoped,target,model));
            Future<?> change;
            try {
                await(entered);
                if (repairFirst) assertKeepLocked(k.id());
                change = pool.submit(() -> {
                    started.countDown();
                    if (delete) service.unkeep(who,asset,rev);
                    else service.editNote(who,asset,"updated",rev);
                });
                await(started);
                if (repairFirst) {
                    assertThatThrownBy(() -> change.get(200,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                } else change.get(10,TimeUnit.SECONDS);
            } finally { resume.countDown(); }
            assertThat(rebuilding.get()).isTrue();
            change.get();
        }
        verify(target,times(repairFirst ? 1 : 0)).add(anyLong(),anyLong(),anyLong(),any(),any());
        var old = new KeepRow(k.id(),rev);
        assertThat(queue.due(now.plusSeconds(1),500)).contains(old);
        doReturn(List.of(old)).when(queue).due(any(),eq(500));
        try (var cleaner = new KeepCleaner(scoped,queue,pg,manager,clock)) {
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(cleaner,"runOnce");
        }
        assertThat(indexed()).isEqualTo(delete ? 0 : 1);
        if (delete) assertThat(rows.find(user,asset)).isEmpty();
        else {
            checkCurrent();
            assertThat(rows.find(user,asset).orElseThrow().note()).isEqualTo("updated");
        }
    }

    @Test void replaceBetweenReads() throws Exception { changeDuringLookup("replace"); }
    @Test void editBetweenReads() throws Exception { changeDuringLookup("edit"); }
    @Test void revokeBetweenReads() throws Exception { changeDuringLookup("revoke"); }

    void changeDuringLookup(String action) throws Exception {
        seed("cloud");
        db.update("UPDATE asset SET fileName='before' WHERE id=?", asset);
        long rev = Long.parseLong(service.keep(who, asset, "s", NoteChange.of("oldnote"), OptionalLong.empty()).rev());
        long originalId = rows.find(user,asset).orElseThrow().id();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var armed = new AtomicBoolean();
        var readConnection = new AtomicLong();
        var readRows = mock(KeepRepository.class, org.mockito.AdditionalAnswers.delegatesTo(rows));
        doAnswer(i -> {
            var records = rows.findByIds(user, i.getArgument(1));
            if (armed.compareAndSet(true, false)) {
                assertThat(records).extracting(Keep::note).containsExactly("oldnote");
                readConnection.set(db.queryForObject("SELECT CONNECTION_ID()", Long.class));
                entered.countDown();
                await(release);
            }
            return records;
        }).when(readRows).findByIds(eq(user), anyCollection());
        var pictures = mock(PictureMapper.class);
        // The isolated fixture has no picture table. Read a reference from the real snapshot connection.
        when(pictures.selectByIds(anyCollection())).thenAnswer(i -> {
            var pic = new Picture();
            pic.setId(asset);
            pic.setSpaceId(user);
            pic.setThumbnailUrl(db.queryForObject("SELECT fileName FROM asset WHERE id=?", String.class, asset));
            return List.of(pic);
        });
        var visibility = new RecallVisibility(assets, pictures, null, devices::liveSources);
        RecallScopeResolver scopes = id -> new RecallScope(id, List.of(user));
        var lookup = new KeepLookupService(readRows, new KeepAssets(assets, scopes, visibility), new DesktopCaller(devices),
                new LookupSearchFixture.Cache(), pg, manager, clock, new com.li.lipicturecloud.config.KeepProperties(300,.55,3,50));
        var query = new float[1024];
        query[0] = .6f;
        query[1] = .8f;
        var search = new LookupSearchFixture(assets, scopes, visibility, lookup, clock, manager, query).service;
        var id = search.createForDesktop(who,"oldnote").searchId();
        armed.set(true);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var pending = executor.submit(() -> search.getForDesktop(who,id,"one",0));
            try {
                await(entered);
                if (action.equals("edit")) {
                    service.editNote(who, asset, "newnote", rev);
                    assertThat(rows.find(user, asset).orElseThrow().note()).isEqualTo("newnote");
                } else {
                    tx.executeWithoutResult(s -> {
                        assertThat(db.queryForObject("SELECT CONNECTION_ID()", Long.class)).isNotEqualTo(readConnection.get());
                        if (action.equals("revoke")) {
                            assertThat(db.update("UPDATE device SET status='REVOKED' WHERE id=?", device)).isOne();
                        } else {
                            // Simulate the atomic replacement contract. The actual replacement entry point is T7-5.
                            assertThat(rows.deleteByAssets(List.of(asset))).containsExactly(
                                    new KeepRow(originalId, rev));
                            assertThat(db.update("UPDATE asset SET fileName='after' WHERE id=?", asset)).isOne();
                            assertThat(db.update("UPDATE asset_segment SET id=? WHERE assetId=?", IdWorker.getId(),asset)).isOne();
                        }
                    });
                }
            } finally {
                release.countDown();
            }
            var page = pending.get(10, TimeUnit.SECONDS);
            assertThat(page.kept()).singleElement().satisfies(item -> {
                assertThat(item.note()).isEqualTo("oldnote");
                assertThat(item.thumbnailUrl()).isEqualTo("before");
                assertThat(item.rev()).isEqualTo(rev);
            });
        }
        assertThat(search.getForDesktop(who,id,"one",0).kept()).isEmpty();
        if (action.equals("edit")) {
            var next = search.createForDesktop(who,"newnote").searchId();
            assertThat(search.getForDesktop(who,next,"one",0).kept()).extracting(KeptItem::note).containsExactly("newnote");
        }
    }

    @ParameterizedTest @CsvSource({"20,true", "120,true", "20,false", "120,false"})
    void measureAccessToValidImageAfterRejectedRows(int count, boolean oldVersions) {
        seed("cloud");
        var vector = new float[1024];
        vector[0] = 1;
        long key = IdWorker.getId();
        var measured = mock(com.li.lipicturecloud.domain.recall.AssetRepository.class,
                org.mockito.AdditionalAnswers.delegatesTo(assets));
        var pictures = mock(PictureMapper.class);
        var pic = new Picture();
        pic.setId(asset);
        pic.setSpaceId(user);
        when(pictures.selectByIds(anyCollection())).thenReturn(List.of(pic));
        var visibility = new RecallVisibility(measured, pictures, null, devices::liveSources);
        RecallScopeResolver scopes = id -> new RecallScope(id, List.of(user));
        // Reuse connections while seeding the isolated fixtures. Timing starts only after commit.
        tx.executeWithoutResult(status -> {
            for (int n = 1; n <= count; n++) {
                long id = oldVersions ? key : IdWorker.getId();
                if (!oldVersions) {
                    db.update("""
                            INSERT INTO asset(id,kind,origin,ownerUserId,spaceId,pictureId,capturedAt,status)
                            VALUES(?,'IMAGE','CLOUD',?,?,?,CURRENT_TIMESTAMP,'READY')
                            """, id,user,other,id);
                    db.update("INSERT INTO asset_segment(id,assetId,pageNo,model,promptVersion) VALUES(?,?,1,'m','v')",id,id);
                    rows.insert(new Keep(id,user,id,"original",null,n,now));
                }
                assertThat(pg.add(id,n,user,Set.of("original"),vector)).isOne();
            }
            long valid = oldVersions ? key : IdWorker.getId();
            rows.insert(new Keep(valid,user,asset,"original",null,500,now));
            assertThat(pg.add(valid,500,user,Set.of("original"),vector)).isOne();
        });
        var cache = new LookupSearchFixture.Cache();
        var lookup = new KeepLookupService(rows, new KeepAssets(measured, scopes, visibility), new DesktopCaller(devices),
                cache, index, manager, Clock.systemUTC(), new com.li.lipicturecloud.config.KeepProperties(300,.55,3,50));
        long start = System.nanoTime();
        lookup.remember("benchmark",who,vector,Set.of("original"));
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        var data = cache.begin("benchmark",user).orElseThrow().hits();
        long segments = mockingDetails(measured).getInvocations().stream()
                .filter(inv -> inv.getMethod().getName().equals("findSegment")).count();
        long batches = mockingDetails(index).getInvocations().stream()
                .filter(inv -> inv.getMethod().getName().equals("search")).count();
        long firstSegmentBatches = mockingDetails(measured).getInvocations().stream()
                .filter(inv -> inv.getMethod().getName().equals("firstSegmentIds")).count();
        System.out.printf("PROBE_KEEP staleVersion=%s rejected=%d batches=%d findSegment=%d firstSegmentIds=%d elapsedMs=%d%n",
                oldVersions, count, batches, segments, firstSegmentBatches, ms);
        assertThat(data.matches()).extracting(KeepHits.Match::assetId).containsExactly(asset);
        assertThat(batches).isEqualTo(count == 20 ? 2 : 3);
        assertThat(segments).isZero();
        assertThat(firstSegmentBatches).isEqualTo(oldVersions ? 1L : batches);
    }
}
