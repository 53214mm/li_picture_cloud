package com.li.lipicturecloud.migration;

import com.zaxxer.hikari.HikariDataSource;
import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RecallSchemaMigrationTest {

    @Test
    void createsAssetTablesWithConstraintsAndIsRepeatable() throws Exception {
        try (HikariDataSource ds = new HikariDataSource()) {
            ds.setJdbcUrl("jdbc:h2:mem:recall_migration;MODE=MySQL;DB_CLOSE_DELAY=-1");
            ds.setUsername("sa");
            ds.setPassword("");
            update(ds);
            update(ds); // 第二次执行不应报错，也不应重复建表

            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                s.execute("INSERT INTO asset (id, kind, origin, ownerUserId, spaceId, pictureId, capturedAt, status)"
                        + " VALUES (1, 'IMAGE', 'CLOUD', 10, 20, 30, CURRENT_TIMESTAMP, 'PENDING')");
                // 同一张上传图只能有一条云端素材（需求013 验收 3）
                assertThatThrownBy(() -> s.execute("INSERT INTO asset (id, kind, origin, ownerUserId, spaceId, pictureId,"
                        + " capturedAt, status) VALUES (2, 'IMAGE', 'CLOUD', 10, 20, 30, CURRENT_TIMESTAMP, 'PENDING')"))
                        .isInstanceOf(SQLException.class);
                // 状态只能取约定的值
                assertThatThrownBy(() -> s.execute("INSERT INTO asset (id, kind, origin, ownerUserId, capturedAt, status)"
                        + " VALUES (3, 'IMAGE', 'CLOUD', 10, CURRENT_TIMESTAMP, 'DONE')"))
                        .isInstanceOf(SQLException.class);
                s.execute("INSERT INTO asset_segment (id, assetId, pageNo, model, promptVersion) VALUES (1, 1, 1, 'm', 'v')");
                // 一条素材同一页只能有一段
                assertThatThrownBy(() -> s.execute("INSERT INTO asset_segment (id, assetId, pageNo, model, promptVersion)"
                        + " VALUES (2, 1, 1, 'm', 'v')")).isInstanceOf(SQLException.class);
                try (ResultSet rs = s.executeQuery("SELECT attempts, nextAttemptAt, claimToken FROM asset WHERE id = 1")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getInt(1)).isZero();
                    assertThat(rs.getTimestamp(2)).isNotNull();
                    assertThat(rs.getString(3)).isNull();
                }
            }
        }
    }

    private static void update(DataSource dataSource) throws Exception {
        update(dataSource, "db/changelog/db.changelog-master.xml");
    }

    private static void update(DataSource dataSource, String changeLog) throws Exception {
        try (Connection connection = dataSource.getConnection();
             ClassLoaderResourceAccessor resourceAccessor = new ClassLoaderResourceAccessor();
        ) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase(
                    changeLog, resourceAccessor, database)) {
                liquibase.update(new Contexts());
            }
        }
    }
}
