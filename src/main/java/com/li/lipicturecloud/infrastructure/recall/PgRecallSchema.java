package com.li.lipicturecloud.infrastructure.recall;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;

import javax.sql.DataSource;
import java.sql.Connection;

public final class PgRecallSchema {
    public static final String CHANGELOG = "db/changelog-pg/db.changelog-pg-master.xml";
    private PgRecallSchema() { }
    public static void migrate(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection();
             ClassLoaderResourceAccessor accessor = new ClassLoaderResourceAccessor()) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase(CHANGELOG, accessor, database)) {
                liquibase.update(new Contexts());
            }
        } catch (Exception e) {
            throw new IllegalStateException("recall pg migration failed", e);
        }
    }
}
