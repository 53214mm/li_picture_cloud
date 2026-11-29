package com.li.lipicturecloud.migration;

import com.zaxxer.hikari.HikariDataSource;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CompanionSchemaMigrationTest {

    /** 2026-10-22 精简删掉的功能对应的表，优化004 用 changeset 删除。 */
    private static final List<String> RETIRED_TABLES = List.of(
            "companion_proposal_reaction", "companion_proposal", "companion_autonomy_contract",
            "companion_presence_usage", "companion_observation_usage",
            "creation_fusion_image", "creation_candidate", "creation_lineage", "creation_task",
            "recipe_execution", "recipe_version", "recipe", "mcp_tool_whitelist", "mcp_connection");

    @Test
    void freshUpdateKeepsCurrentTablesRetiresRemovedFeaturesAndIsRepeatable() throws Exception {
        try (HikariDataSource dataSource = new HikariDataSource()) {
            dataSource.setJdbcUrl("jdbc:h2:mem:companion_migration;MODE=MySQL;DB_CLOSE_DELAY=-1");
            dataSource.setUsername("sa");
            dataSource.setPassword("");

            update(dataSource);
            assertCompanionTables(dataSource, 1, 1);
            assertMoodRelationshipMemoryTables(dataSource, 1);
            assertChatTables(dataSource, 1);
            assertModelGatewayTables(dataSource, 1);
            assertCapabilityTables(dataSource, 1);
            assertTrialLedgerTable(dataSource, 1);
            assertChatEpisodeTables(dataSource, 2);
            assertVisionPreferenceTable(dataSource, 1);
            assertChatPreferenceTable(dataSource, 1);
            assertObservationIndexes(dataSource, true);

            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            for (String table : RETIRED_TABLES) {
                assertThat(jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
                        WHERE LOWER(TABLE_SCHEMA) = 'public' AND LOWER(TABLE_NAME) = ?
                        """, Integer.class, table)).as(table).isZero();
            }
            assertThat(columnExists(jdbcTemplate, "companion_chat_boundary", "chatEpoch")).isFalse();
            // 老表基线只对 MySQL 生效；H2 测试库不会被它建表。
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID LIKE '20261129-baseline-%'", Integer.class)).isZero();

            // 再执行一次：所有变更都已记录，不报错，也不重复执行。
            Integer before = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG", Integer.class);
            update(dataSource);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG", Integer.class))
                    .isEqualTo(before);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID LIKE '20261129-retire-%'", Integer.class))
                    .isEqualTo(RETIRED_TABLES.size() + 1);
        }
    }

    @Test
    void addsIndexesForFeedObservationQueries() throws Exception {
        try (HikariDataSource dataSource = new HikariDataSource()) {
            dataSource.setJdbcUrl("jdbc:h2:mem:companion_observation_indexes;MODE=MySQL;DB_CLOSE_DELAY=-1");
            dataSource.setUsername("sa");
            dataSource.setPassword("");

            update(dataSource);

            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            assertThat(indexExists(jdbcTemplate, "companion_feed_run", "idx_companion_feed_observation_time")).isTrue();
            assertThat(indexExists(jdbcTemplate, "companion_feed_run", "idx_companion_feed_observation_status_time")).isTrue();
            assertThat(indexExists(jdbcTemplate, "companion_feed_run", "idx_companion_feed_observation_correlation")).isTrue();
        }
    }

    @Test
    void rerunRecoversWhenDdlCommittedBeforeLiquibaseRecordedTheChangeSet() throws Exception {
        try (HikariDataSource dataSource = new HikariDataSource()) {
            dataSource.setJdbcUrl("jdbc:h2:mem:companion_migration_resume;MODE=MySQL;DB_CLOSE_DELAY=-1");
            dataSource.setUsername("sa");
            dataSource.setPassword("");

            update(dataSource);
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            assertThat(jdbcTemplate.update("DELETE FROM DATABASECHANGELOG WHERE ID = '20260813-10'"))
                    .isEqualTo(1);

            update(dataSource);

            assertCompanionTables(dataSource, 1, 1);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '20260813-10'", Integer.class))
                    .isEqualTo(1);
        }
    }

    @Test
    void rerunRecoversWhenMysqlCommittedVisionUsageDdlBeforeRecordingIt() throws Exception {
        try (HikariDataSource dataSource = new HikariDataSource()) {
            dataSource.setJdbcUrl("jdbc:h2:mem:companion_migration_resume_vision_usage;MODE=MySQL;DB_CLOSE_DELAY=-1");
            dataSource.setUsername("sa");
            dataSource.setPassword("");

            update(dataSource);
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            assertThat(jdbcTemplate.update("DELETE FROM DATABASECHANGELOG WHERE ID IN ('20260813-17', '20260813-18')"))
                    .isEqualTo(2);

            update(dataSource);

            assertCompanionTables(dataSource, 1, 1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM DATABASECHANGELOG
                    WHERE ID IN ('20260813-17', '20260813-18')
                    """, Integer.class)).isEqualTo(2);
        }
    }

    @Test
    void existingMalformedTableStopsInsteadOfBeingSilentlyMarkedAsMigrated() throws Exception {
        try (HikariDataSource dataSource = new HikariDataSource()) {
            dataSource.setJdbcUrl("jdbc:h2:mem:companion_migration_malformed;MODE=MySQL;DB_CLOSE_DELAY=-1");
            dataSource.setUsername("sa");
            dataSource.setPassword("");
            new JdbcTemplate(dataSource).execute("CREATE TABLE companion (id BIGINT PRIMARY KEY)");

            assertThatThrownBy(() -> update(dataSource))
                    .hasMessageContaining("Precondition");
        }
    }

    @Test
    void upgradesLegacyRunsToRequestedPoliciesAndBackfillsGrowthProvenance() throws Exception {
        try (HikariDataSource dataSource = new HikariDataSource()) {
            dataSource.setJdbcUrl("jdbc:h2:mem:companion_provenance_upgrade;MODE=MySQL;DB_CLOSE_DELAY=-1");
            dataSource.setUsername("sa");
            dataSource.setPassword("");

            update(dataSource, "db/changelog/changes/2026-08-11-companion-life-core.xml");
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            insertLegacyRun(jdbcTemplate, 101L, "DEMO_DETERMINISTIC");
            insertLegacyRun(jdbcTemplate, 102L, "METADATA_DETERMINISTIC");
            jdbcTemplate.update("""
                    INSERT INTO companion_growth_record
                    (id, feedingRunId, companionId, pictureId, eventType, lifeExperienceDelta,
                     traitDeltaJson, skillDeltaJson, snapshotJson, reason, nutritionMode,
                     contentUnderstood, balanceVersion, idempotencyKey, correlationId, createTime)
                    VALUES (201, 101, 11, 102, 'PICTURE_FED', 42, '{}', '{}', '{}', 'legacy',
                            'DEMO_DETERMINISTIC', FALSE, 'life-core-v1',
                            '6f26d166-0a82-4d9f-8a61-6c21cf2e59d0',
                            'fef53056-2d9f-467d-9b1d-1afe9a6638fe', CURRENT_TIMESTAMP)
                    """);

            update(dataSource);

            assertThat(jdbcTemplate.queryForObject(
                    "SELECT requestedPolicy FROM companion_feed_run WHERE id = 101", String.class))
                    .isEqualTo("DEMO_ONLY");
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT requestedPolicy FROM companion_feed_run WHERE id = 102", String.class))
                    .isEqualTo("METADATA_ONLY");
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT providerCode FROM companion_growth_record WHERE id = 201", String.class))
                    .isEqualTo("internal");
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT modelCode FROM companion_growth_record WHERE id = 201", String.class))
                    .isEqualTo("demo-v1");
            assertThat(columnExists(jdbcTemplate, "companion_feed_run", "requestedProviderCode")).isTrue();
            assertThat(columnExists(jdbcTemplate, "companion_feed_run", "requestedModelCode")).isTrue();
            assertThat(columnExists(jdbcTemplate, "companion_growth_record", "promptVersion")).isTrue();
            assertThat(columnExists(jdbcTemplate, "companion_growth_record", "resultSchemaVersion")).isTrue();
            assertThat(columnExists(jdbcTemplate, "companion_growth_record", "confidence")).isTrue();
            assertThat(columnExists(jdbcTemplate, "companion_growth_record", "fallbackReasonCode")).isTrue();
        }
    }

    @Test
    void resumesWhenMysqlCommittedTheFeedRunRenameBeforeLiquibaseRecordedIt() throws Exception {
        try (HikariDataSource dataSource = new HikariDataSource()) {
            dataSource.setJdbcUrl("jdbc:h2:mem:companion_provenance_resume_rename;MODE=MySQL;DB_CLOSE_DELAY=-1");
            dataSource.setUsername("sa");
            dataSource.setPassword("");

            update(dataSource, "db/changelog/changes/2026-08-11-companion-life-core.xml");
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("ALTER TABLE companion_feed_run RENAME COLUMN nutritionMode TO requestedPolicy");

            update(dataSource);

            assertThat(columnExists(jdbcTemplate, "companion_feed_run", "requestedProviderCode")).isTrue();
            assertThat(columnExists(jdbcTemplate, "companion_feed_run", "requestedModelCode")).isTrue();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '20260813-01'", Integer.class))
                    .isEqualTo(1);
        }
    }

    @Test
    void stopsMigrationWhenLegacyNutritionModeIsNotOneOfTheKnownValues() throws Exception {
        try (HikariDataSource dataSource = new HikariDataSource()) {
            dataSource.setJdbcUrl("jdbc:h2:mem:companion_provenance_invalid_legacy;MODE=MySQL;DB_CLOSE_DELAY=-1");
            dataSource.setUsername("sa");
            dataSource.setPassword("");

            update(dataSource, "db/changelog/changes/2026-08-11-companion-life-core.xml");
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            insertLegacyRun(jdbcTemplate, 301L, "UNKNOWN_LEGACY_MODE");

            assertThatThrownBy(() -> update(dataSource))
                    .hasMessageContaining("Expected '0' got '1'");
        }
    }

    @Test
    void stopsMigrationWhenLegacyGrowthModeIsNotOneOfTheKnownValues() throws Exception {
        try (HikariDataSource dataSource = new HikariDataSource()) {
            dataSource.setJdbcUrl("jdbc:h2:mem:companion_provenance_invalid_legacy_growth;MODE=MySQL;DB_CLOSE_DELAY=-1");
            dataSource.setUsername("sa");
            dataSource.setPassword("");

            update(dataSource, "db/changelog/changes/2026-08-11-companion-life-core.xml");
            insertLegacyGrowth(new JdbcTemplate(dataSource), 401L, "UNKNOWN_LEGACY_MODE");

            assertThatThrownBy(() -> update(dataSource))
                    .hasMessageContaining("Expected '0' got '1'");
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

    private static void rollback(DataSource dataSource) throws Exception {
        int appliedChangeSets = new JdbcTemplate(dataSource).queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG", Integer.class);
        rollback(dataSource, appliedChangeSets);
    }

    private static void rollback(DataSource dataSource, int changeSetCount) throws Exception {
        try (Connection connection = dataSource.getConnection();
             ClassLoaderResourceAccessor resourceAccessor = new ClassLoaderResourceAccessor();
        ) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase(
                    "db/changelog/db.changelog-master.xml", resourceAccessor, database)) {
                liquibase.rollback(changeSetCount, new Contexts(), new LabelExpression());
            }
        }
    }

    private static void assertCompanionTables(DataSource dataSource, int expectedCoreTableCount,
                                              int expectedVisionUsageTableCount) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        for (String table : List.of(
                "companion", "companion_skill", "companion_feed_run", "companion_growth_record")) {
            Integer count = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
                    WHERE LOWER(TABLE_SCHEMA) = 'public' AND LOWER(TABLE_NAME) = ?
                    """, Integer.class, table);
            assertThat(count).as(table).isEqualTo(expectedCoreTableCount);
        }
        Integer visionUsageCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
                WHERE LOWER(TABLE_SCHEMA) = 'public' AND LOWER(TABLE_NAME) = 'companion_vision_usage'
                """, Integer.class);
        assertThat(visionUsageCount).as("companion_vision_usage").isEqualTo(expectedVisionUsageTableCount);
    }

    private static void insertLegacyRun(JdbcTemplate jdbcTemplate, long id, String nutritionMode) {
        jdbcTemplate.update("""
                INSERT INTO companion_feed_run
                (id, companionId, subjectId, pictureId, idempotencyKey, requestFingerprint,
                 correlationId, status, nutritionMode, contentUnderstood, resultGrowthRecordId,
                 safeErrorCode, safeErrorMessage, safeErrorTime, attemptCount, revision, createTime, updateTime)
                VALUES (?, 11, 7, 102, ?,
                        'f874b3c9fcbec3f749fe12d7ea01bcf09b83244cbe3b16745486df590f3ec97d',
                        'fef53056-2d9f-467d-9b1d-1afe9a6638fe', 'PROCESSING', ?, FALSE,
                        NULL, NULL, NULL, NULL, 1, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, "legacy-feed-key-" + id, nutritionMode);
    }

    private static boolean columnExists(JdbcTemplate jdbcTemplate, String tableName, String columnName) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
                WHERE LOWER(TABLE_SCHEMA) = 'public' AND LOWER(TABLE_NAME) = LOWER(?)
                  AND LOWER(COLUMN_NAME) = LOWER(?)
                """, Integer.class, tableName, columnName);
        return count != null && count == 1;
    }

    private static boolean indexExists(JdbcTemplate jdbcTemplate, String tableName, String indexName) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES
                WHERE LOWER(TABLE_SCHEMA) = 'public' AND LOWER(TABLE_NAME) = LOWER(?)
                  AND LOWER(INDEX_NAME) = LOWER(?)
                """, Integer.class, tableName, indexName);
        return count != null && count == 1;
    }

    private static void insertLegacyGrowth(JdbcTemplate jdbcTemplate, long id, String nutritionMode) {
        jdbcTemplate.update("""
                INSERT INTO companion_growth_record
                (id, feedingRunId, companionId, pictureId, eventType, lifeExperienceDelta,
                 traitDeltaJson, skillDeltaJson, snapshotJson, reason, nutritionMode,
                 contentUnderstood, balanceVersion, idempotencyKey, correlationId, createTime)
                VALUES (?, 101, 11, 102, 'PICTURE_FED', 42, '{}', '{}', '{}', 'legacy', ?, FALSE,
                        'life-core-v1', '6f26d166-0a82-4d9f-8a61-6c21cf2e59d0',
                        'fef53056-2d9f-467d-9b1d-1afe9a6638fe', CURRENT_TIMESTAMP)
                """, id, nutritionMode);
    }

    private static void assertChatEpisodeTables(DataSource dataSource, int expected) {
        assertThat(new JdbcTemplate(dataSource).queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
                WHERE LOWER(TABLE_SCHEMA) = 'public'
                  AND LOWER(TABLE_NAME) IN ('companion_chat_episode', 'companion_chat_boundary')
                """, Integer.class)).isEqualTo(expected);
    }

    private static void assertVisionPreferenceTable(DataSource dataSource, int expected) {
        assertThat(new JdbcTemplate(dataSource).queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
                WHERE LOWER(TABLE_SCHEMA) = 'public' AND LOWER(TABLE_NAME) = 'model_vision_preference'
                """, Integer.class)).isEqualTo(expected);
    }

    private static void assertChatPreferenceTable(DataSource dataSource, int expected) {
        assertThat(new JdbcTemplate(dataSource).queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
                WHERE LOWER(TABLE_SCHEMA) = 'public' AND LOWER(TABLE_NAME) = 'companion_chat_preference'
                """, Integer.class)).isEqualTo(expected);
    }

    private static void assertMoodRelationshipMemoryTables(DataSource dataSource, int expectedTableCount) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        for (String table : List.of("companion_mood", "companion_relationship", "companion_memory")) {
            Integer count = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
                    WHERE LOWER(TABLE_SCHEMA) = 'public' AND LOWER(TABLE_NAME) = ?
                    """, Integer.class, table);
            assertThat(count).as(table).isEqualTo(expectedTableCount);
        }
    }

    private static void assertChatTables(DataSource dataSource, int expectedTableCount) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        for (String table : List.of("companion_chat_message", "companion_chat_usage")) {
            Integer count = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
                    WHERE LOWER(TABLE_SCHEMA) = 'public' AND LOWER(TABLE_NAME) = ?
                    """, Integer.class, table);
            assertThat(count).as(table).isEqualTo(expectedTableCount);
        }
    }

    private static void assertModelGatewayTables(DataSource dataSource, int expectedTableCount) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        for (String table : List.of("model_connection", "credential_vault",
                "model_usage_record", "task_routing_rule")) {
            Integer count = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
                    WHERE LOWER(TABLE_SCHEMA) = 'public' AND LOWER(TABLE_NAME) = ?
                    """, Integer.class, table);
            assertThat(count).as(table).isEqualTo(expectedTableCount);
        }
    }

    private static void assertCapabilityTables(DataSource dataSource, int expectedTableCount) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
                WHERE LOWER(TABLE_SCHEMA) = 'public' AND LOWER(TABLE_NAME) = 'model_capability_profile'
                """, Integer.class);
        assertThat(count).as("model_capability_profile").isEqualTo(expectedTableCount);
    }

    private static void assertTrialLedgerTable(DataSource dataSource, int expectedTableCount) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
                WHERE LOWER(TABLE_SCHEMA) = 'public' AND LOWER(TABLE_NAME) = 'platform_trial_ledger'
                """, Integer.class);
        assertThat(count).as("platform_trial_ledger").isEqualTo(expectedTableCount);
    }

    private static void assertObservationIndexes(DataSource dataSource, boolean expected) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        for (String index : List.of(
                "idx_companion_feed_observation_time",
                "idx_companion_feed_observation_status_time",
                "idx_companion_feed_observation_correlation")) {
            assertThat(indexExists(jdbcTemplate, "companion_feed_run", index)).as(index).isEqualTo(expected);
        }
    }

}
