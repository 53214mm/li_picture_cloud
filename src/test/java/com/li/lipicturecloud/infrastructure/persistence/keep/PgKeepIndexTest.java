package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.li.lipicturecloud.application.keep.KeepIndex;
import com.li.lipicturecloud.config.SharedTestIdentifiers;
import com.li.lipicturecloud.domain.keep.*;
import com.li.lipicturecloud.infrastructure.persistence.recall.MybatisAssetRepository;
import com.li.lipicturecloud.mapper.AssetMapper;
import com.li.lipicturecloud.mapper.KeepMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;

class PgKeepIndexTest extends KeepIndexContract {
    private static KeepRepository repo;
    private static MybatisAssetRepository assets;
    private static KeepIndex pg;
    private static TransactionTemplate tx;
    private static JdbcTemplate mysql;

    @Override KeepIndex index() { return pg; }

    static DataSource isolated(String name, String driver) {
        String prefix = "KEEP_IT_" + name + "_";
        String url = System.getenv(prefix + "URL");
        if (url == null || !url.matches("jdbc:" + driver + "://127[.]0[.]0[.]1:[0-9]{4,5}/[a-z0-9_]+_keep_it")
                || url.contains(":3306/") || url.contains(":5433/"))
            throw new IllegalArgumentException("Expected an isolated loopback _keep_it database");
        return new DriverManagerDataSource(url, Objects.requireNonNull(System.getenv(prefix+"USER")),
                Objects.requireNonNull(System.getenv(prefix+"PASSWORD")));
    }

    @BeforeAll static void prepare() throws Exception {
        Assumptions.assumeTrue(System.getenv("KEEP_IT_MYSQL_URL") != null || System.getenv("KEEP_IT_PG_URL") != null,
                "Requires fresh isolated MySQL and pgvector");
        var db = isolated("MYSQL", "mysql");
        var vectors = isolated("PG", "postgresql");
        KeepChangelogTest.check(db, false);
        KeepChangelogTest.check(vectors, true);
        pg = new PgKeepIndex(vectors);
        mysql = new JdbcTemplate(db);
        tx = new TransactionTemplate(new DataSourceTransactionManager(db));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var config = new MybatisConfiguration();
        config.addMapper(KeepMapper.class);
        config.addMapper(AssetMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setGlobalConfig(SharedTestIdentifiers.configure(config));
        factory.setDataSource(db);
        factory.setConfiguration(config);
        var session = new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        repo = new MybatisKeepRepository(session.getMapper(KeepMapper.class));
        assets = new MybatisAssetRepository(session.getMapper(AssetMapper.class), null, null, null);
    }

    @Test void imageLockBlocksStatusChangeUntilCallerFinishes() throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            tx.executeWithoutResult(status -> {
                assertThat(assets.lockReadyImage(93)).isTrue();
                var other = executor.submit(() -> tx.executeWithoutResult(writer -> {
                    mysql.execute("SET SESSION innodb_lock_wait_timeout=1");
                    mysql.update("UPDATE asset SET status='DELETING' WHERE id=93");
                    writer.setRollbackOnly();
                }));
                assertThatThrownBy(() -> other.get(8,TimeUnit.SECONDS)).rootCause()
                        .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getErrorCode()).isEqualTo(1205));
                mysql.update("UPDATE asset SET status='DELETING' WHERE id=93");
                assertThat(assets.lockReadyImage(93)).isFalse();
                status.setRollbackOnly();
            });
            assertThat(executor.submit(() -> tx.execute(s -> assets.lockReadyImage(93))).get(8,TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void actualMysqlRoundTripAndAssetLock() {
        var keep = new Keep(200, 21, 93, "q", "🌿".repeat(256), 3, Instant.parse("2026-12-12T12:12:12Z"));
        tx.executeWithoutResult(status -> {
            assertThat(assets.lockReadyImage(93)).isTrue();
            assertThat(assets.lockReadyImage(91)).isFalse();
            repo.insert(keep);
            assertThat(repo.lock(21,93)).contains(keep);
            assertThat(repo.findByIds(21,List.of(200L))).containsExactly(keep);
            assertThat(repo.deleteByAssets(List.of(93L))).containsExactly(new KeepRow(200,3));
            assertThat(repo.find(21,93)).isEmpty();
            status.setRollbackOnly();
        });
    }

    @Test void failedIndexWriteRollsBackMysql() {
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            repo.insert(KeepRepositoryIntegrationTest.row(250, 25, 250));
            pg.add(250,350,25,TERMS,new float[]{1,2});
        })).isInstanceOf(DataAccessException.class);
        assertThat(repo.find(25,250)).isEmpty();
        assertThat(pg.existing(List.of(new KeepRow(250,350)))).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"301,false,false","302,false,true","303,true,false","304,true,true"})
    void pendingMysqlWriteBlocksCleanup(long id, boolean update, boolean rollback) {
        if (update) {
            repo.insert(KeepRepositoryIntegrationTest.row(id, id, id));
            pg.add(id,id+100,id,TERMS,vector(0));
        }
        long next = update ? id - 1 : id + 100;
        var key = new KeepRow(id, next);
        var started = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var cleaner = tx.execute(status -> {
                if (update) assertThat(repo.update(id,id+100,"updated",null,Instant.now(),next)).isOne();
                else repo.insert(KeepRepositoryIntegrationTest.row(id,id,id));
                assertThat(pg.add(id,next,id,TERMS,vector(0))).isOne();
                var task = executor.submit(() -> {
                    // A real MySQL lock wait timeout establishes contention independently of scheduling.
                    assertThatThrownBy(() -> tx.executeWithoutResult(reader -> {
                        mysql.execute("SET SESSION innodb_lock_wait_timeout=1");
                        repo.lockRev(id);
                    })).rootCause().isInstanceOfSatisfying(SQLException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo(1205));
                    return tx.execute(reader -> {
                        started.countDown();
                        if (repo.lockRev(id).equals(Optional.of(next))) return 0;
                        return pg.remove(id,next);
                    });
                });
                try {
                    assertThat(started.await(8,TimeUnit.SECONDS)).isTrue();
                    assertThatThrownBy(() -> task.get(150,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                } catch (InterruptedException e) { throw new AssertionError(e); }
                if (rollback) status.setRollbackOnly();
                return task;
            });
            assertThat(cleaner.get(10,TimeUnit.SECONDS)).isEqualTo(rollback ? 1 : 0);
        } catch (Exception e) { throw new AssertionError(e); }
        assertThat(pg.existing(List.of(key)).contains(key)).isEqualTo(!rollback);
        assertThat(repo.find(id,id).map(Keep::rev)).isEqualTo(rollback && !update
                ? Optional.empty() : Optional.of(rollback ? id+100 : next));
        if (update) assertThat(pg.existing(List.of(new KeepRow(id,id+100)))).hasSize(1);
    }
}
