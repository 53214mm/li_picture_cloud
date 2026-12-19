package com.li.lipicturecloud.infrastructure.persistence.keep;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.LiquibaseException;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.util.*;

import static org.assertj.core.api.Assertions.*;

class KeepChangelogTest {
    static final String MYSQL = "keep/master.xml";
    static final String PG = "db/changelog-pg/db.changelog-pg-master.xml";
    static final String BAD = "keep/conflict.xml";

    static void migrate(DataSource ds, String file, boolean rollback) throws Exception {
        // Each simulated restart must inspect the database, even after an in-process rollback.
        liquibase.Scope.getCurrentScope().getSingleton(liquibase.changelog.FastCheckService.class).clearCache();
        try (var connection = ds.getConnection();
             var access = new ClassLoaderResourceAccessor();
             var changes = new Liquibase(file, access, new JdbcConnection(connection))) {
            if (rollback) changes.rollback(1, "");
            else changes.update(new Contexts());
        }
    }

    static void seed(JdbcTemplate jdbc) {
        jdbc.update("""
                INSERT INTO document(id,spaceId,userId,name,fileSize,pageCount,cosKey,format)
                VALUES (91,2,7,'pdf',1,1,'pdf','PDF'),(92,2,7,'text',1,1,'txt','TXT')
                """);
        jdbc.update("""
                INSERT INTO asset(id,kind,origin,ownerUserId,spaceId,documentId,sourceId,capturedAt,status)
                VALUES (91,'PDF','CLOUD',7,2,91,NULL,now(),'READY'),(92,'TEXT','CLOUD',7,2,92,NULL,now(),'READY'),
                       (93,'IMAGE','DEVICE',7,NULL,NULL,12,now(),'READY')
                """);
    }

    static void check(DataSource ds, boolean pg) throws Exception {
        var jdbc = new JdbcTemplate(ds);
        String file = pg ? PG : MYSQL;
        String table = pg ? "recall_keep_index" : "asset_keep";
        String prior = pg ? "recall_segment_index" : "asset";
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where lower(table_name) in (?,?)",
                Integer.class, table, prior)).as("requires a fresh isolated database").isZero();
        migrate(ds, file, false);
        migrate(ds, file, false);
        assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class)).isZero();
        migrate(ds, file, true);
        if (pg) {
            jdbc.update("""
                    insert into recall_segment_index(segment_id,asset_id,origin,owner_user_id,captured_at,terms,desc_vec,text_vec)
                    select 93,93,'DEVICE',7,now(),array['demo'],v,v from (select array_fill(1::real,array[1024])::vector v) q
                    """);
        } else seed(jdbc);
        String snapshot = pg ? "select segment_id,asset_id,origin,owner_user_id,captured_at,terms::text,desc_vec::text,text_vec::text from recall_segment_index"
                : "select a.*,d.format,d.name from asset a left join document d on a.documentId=d.id order by a.id";
        var old = jdbc.queryForList(snapshot);
        assertThat(old).hasSize(pg ? 1 : 3);
        migrate(ds, BAD, false);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where lower(table_name)=?",
                Integer.class, table)).isOne();
        assertThat(jdbc.queryForObject("select count(*) from DATABASECHANGELOG where id=?",
                Integer.class, pg ? "pg-20261219-keep" : "20261219-keep")).isZero();
        assertThatThrownBy(() -> migrate(ds, file, false)).isInstanceOf(LiquibaseException.class);
        assertThat(jdbc.queryForObject("select count(*) from DATABASECHANGELOG where id=?",
                Integer.class, pg ? "pg-20261219-keep" : "20261219-keep")).isZero();
        migrate(ds, BAD, true);
        migrate(ds, file, false);
        assertThat(jdbc.queryForList(snapshot)).isEqualTo(old);
        migrate(ds, file, true);
        assertThat(jdbc.queryForList(snapshot)).isEqualTo(old);
        migrate(ds, file, false);
    }

    @Test void freshUpgradeRepeatConflictAndRollback() throws Exception {
        check(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() +
                ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""), false);
    }
}
