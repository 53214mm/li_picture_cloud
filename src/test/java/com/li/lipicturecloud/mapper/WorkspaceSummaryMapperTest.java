package com.li.lipicturecloud.mapper;

import com.li.lipicturecloud.application.workspace.WorkspacePictureRouting;
import com.li.lipicturecloud.application.workspace.WorkspaceSummary;
import com.li.lipicturecloud.application.workspace.WorkspaceSummaryService;
import com.li.lipicturecloud.config.RecallProperties;
import com.li.lipicturecloud.manager.auth.AuthorizationManager;
import com.li.lipicturecloud.manager.auth.model.AuthorizationSubject;
import com.zaxxer.hikari.HikariDataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.shardingsphere.driver.api.yaml.YamlShardingSphereDataSourceFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:workspace;MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
@Transactional
@Sql("classpath:e2e-schema.sql")
class WorkspaceSummaryMapperTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired WorkspaceSummaryService service;
    @Autowired WorkspaceSummaryMapper mapper;
    @Autowired SpaceUserMapper memberships;
    @Autowired AuthorizationManager authorization;
    @Autowired RecallProperties recall;

    @Test void countsLiveCloudOriginalsOnceEvenForMultiPageAndMultiBlockDocuments() {
        jdbc.update("INSERT INTO space(id,userId,spaceType) VALUES(7,90,1),(8,90,1)");
        jdbc.update("INSERT INTO space_user(id,spaceId,userId,spaceRole) VALUES(1,7,11,'viewer')");
        jdbc.update("""
                INSERT INTO picture(id,userId,spaceId,name,url,isDelete) VALUES
                (1,22,7,'live','x',0),(2,22,7,'deleted','x',1),(3,22,null,'public','x',0),
                (4,11,8,'not visible','x',0),(5,23,7,'failed','x',0)
                """);
        jdbc.update("""
                INSERT INTO document(id,userId,spaceId,name,cosKey,fileSize,pageCount,format) VALUES
                (1,22,7,'pdf','x',20,3,'PDF'),(2,22,7,'text','x',20,2,'MD')
                """);
        jdbc.update("""
                INSERT INTO asset(id,kind,origin,ownerUserId,spaceId,pictureId,documentId,status,capturedAt) VALUES
                (31,'IMAGE','CLOUD',22,7,1,null,'READY',CURRENT_TIMESTAMP),
                (32,'PDF','CLOUD',22,7,null,1,'READY',CURRENT_TIMESTAMP),
                (33,'TEXT','CLOUD',22,7,null,2,'PROCESSING',CURRENT_TIMESTAMP),
                (34,'IMAGE','CLOUD',23,7,5,null,'FAILED',CURRENT_TIMESTAMP),
                (35,'IMAGE','CLOUD',22,7,2,null,'READY',CURRENT_TIMESTAMP),
                (36,'IMAGE','CLOUD',22,7,99,null,'READY',CURRENT_TIMESTAMP),
                (37,'IMAGE','DEVICE',11,7,null,null,'READY',CURRENT_TIMESTAMP)
                """);
        jdbc.update("""
                INSERT INTO asset_segment(id,assetId,pageNo,model,promptVersion) VALUES
                (41,31,1,'m','p'),(42,32,1,'m','p'),(43,32,3,'m','p'),
                (44,33,1,'m','p'),(45,33,2,'m','p'),(46,35,1,'m','p'),(47,36,1,'m','p'),(48,37,1,'m','p')
                """);
        assertThat(mapper.countPictures(List.of(7L))).containsExactly(new WorkspaceSummaryMapper.Total(7, 2));
        assertThat(mapper.countDocuments(List.of(7L))).containsExactly(new WorkspaceSummaryMapper.Total(7, 2));
        var result = service.summarize(AuthorizationSubject.user(11L));
        assertThat(result.complete()).isTrue();
        assertThat(result.spaces()).containsExactly(new WorkspaceSummary.Space("7", "joined", false, 4, 2, 1, 1, 0));
    }

    @Test void ignoresDeletedPublicAndStaleMembershipsAndDoesNotExpandAnAdministratorScope() {
        jdbc.update("""
                INSERT INTO space(id,userId,spaceType,isDelete) VALUES
                  (1,11,0,0),(2,11,1,0),(3,77,1,0),(4,45,0,0),(5,77,1,1),(6,77,1,0),(7,11,0,1)
                """);
        jdbc.update("""
                INSERT INTO space_user(id,spaceId,userId,spaceRole) VALUES
                  (1,2,11,'admin'),(2,3,11,'viewer'),(3,4,11,'admin'),(4,5,11,'admin'),(5,99,11,'admin')
                """);
        var result = service.summarize(AuthorizationSubject.user(11L));
        assertThat(result.spaces()).extracting(WorkspaceSummary.Space::spaceId).containsExactly("1", "2", "3");
        assertThat(result.spaces()).extracting(WorkspaceSummary.Space::canUpload).containsExactly(true, true, false);
        var admin = service.summarize(AuthorizationSubject.platformAdmin(11L));
        assertThat(admin.spaces()).extracting(WorkspaceSummary.Space::spaceId).containsExactly("1", "2", "3");
        assertThat(admin.spaces()).allMatch(WorkspaceSummary.Space::canUpload);
        // 测试的两次读取共用一个事务，使用同一 MyBatis 会话撤销成员关系。
        assertThat(memberships.deleteById(2L)).isOne();
        assertThat(service.summarize(AuthorizationSubject.user(11L)).spaces())
                .extracting(WorkspaceSummary.Space::spaceId).containsExactly("1", "2");
        assertThat(service.summarize(AuthorizationSubject.user(45L)).spaces())
                .extracting(WorkspaceSummary.Space::spaceId).containsExactly("4");
    }

    @Test void rejectsWrongKindSpaceOriginAndInvalidSegmentsWithoutHidingOriginals() {
        jdbc.update("INSERT INTO space(id,userId) VALUES(7,11)");
        jdbc.update("""
                INSERT INTO picture(id,userId,spaceId,name,url) VALUES
                (1,11,7,'missing','x'),(2,11,7,'wrong space','x'),(3,11,7,'device','x'),
                (4,11,7,'deleting','x'),(5,11,7,'no segment','x'),(6,11,7,'pending','x')
                """);
        jdbc.update("""
                INSERT INTO document(id,userId,spaceId,name,cosKey,fileSize,pageCount,format) VALUES
                (1,11,7,'type','x',20,1,'PDF'),(2,11,7,'range','x',20,2,'PDF'),
                (3,11,7,'text','x',20,2,'DOCX'),(4,11,7,'text','x',20,1,'TXT')
                """);
        jdbc.update("""
                INSERT INTO asset(id,kind,origin,ownerUserId,spaceId,pictureId,documentId,status,capturedAt) VALUES
                (2,'IMAGE','CLOUD',11,8,2,null,'READY',CURRENT_TIMESTAMP),
                (3,'IMAGE','DEVICE',11,7,3,null,'READY',CURRENT_TIMESTAMP),
                (4,'IMAGE','CLOUD',11,7,4,null,'DELETING',CURRENT_TIMESTAMP),
                (5,'IMAGE','CLOUD',11,7,5,null,'READY',CURRENT_TIMESTAMP),
                (6,'IMAGE','CLOUD',11,7,6,null,'PENDING',CURRENT_TIMESTAMP),
                (7,'TEXT','CLOUD',11,7,null,1,'READY',CURRENT_TIMESTAMP),
                (8,'PDF','CLOUD',11,7,null,2,'READY',CURRENT_TIMESTAMP),
                (9,'TEXT','CLOUD',11,7,null,3,'READY',CURRENT_TIMESTAMP),
                (10,'TEXT','CLOUD',11,7,null,4,'FAILED',CURRENT_TIMESTAMP)
                """);
        jdbc.update("""
                INSERT INTO asset_segment(id,assetId,pageNo,model,promptVersion) VALUES
                (2,2,1,'m','p'),(3,3,1,'m','p'),(7,7,1,'m','p'),(8,8,3,'m','p'),(9,9,1,'m','p'),(10,9,2,'m','p')
                """);
        assertThat(service.summarize(AuthorizationSubject.user(11L)).spaces()).containsExactly(
                new WorkspaceSummary.Space("7", "owned", true, 10, 1, 1, 1, 7));
    }

    // 只替换隔离连接，保留仓库的路由和算法。两个查看者的自建项不同，查询顺序相反。
    @ParameterizedTest
    @ValueSource(strings = {"static", "dynamic"})
    void countsBothUploadersInEitherSpaceOrder(String mode) throws Exception {
        String path = "sharding/" + mode + ".yaml";
        String yaml = new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
        String rules = yaml.substring(0, yaml.indexOf("dataSources:")) + yaml.substring(yaml.indexOf("rules:"));
        try (var physical = new HikariDataSource()) {
            physical.setJdbcUrl("jdbc:h2:mem:workspace_" + mode + ";MODE=MySQL;NON_KEYWORDS=USER");
            physical.setUsername("sa");
            new ResourceDatabasePopulator(new ClassPathResource("e2e-schema.sql")).execute(physical);
            var migration = new SpringLiquibase();
            migration.setDataSource(physical);
            migration.setChangeLog("classpath:/db/changelog/db.changelog-master.xml");
            migration.afterPropertiesSet();
            var db = new JdbcTemplate(physical);
            db.update("INSERT INTO space(id,userId,spaceType) VALUES(12,11,1),(13,90,1),(17,80,1)");
            db.update("""
                    INSERT INTO space_user(id,spaceId,userId,spaceRole) VALUES
                    (1,12,11,'admin'),(2,13,11,'viewer'),(3,17,11,'viewer'),
                    (4,12,90,'viewer'),(5,13,90,'admin'),(6,17,90,'viewer')
                    """);
            for (int i = 0; i < 4; i++) {
                db.execute("CREATE TABLE picture_" + i + " AS SELECT * FROM picture WHERE 1=0");
            }
            for (int uploader : List.of(22, 23)) {
                int shard = mode.equals("static") ? uploader % 2 : 13 % 4;
                db.update("INSERT INTO picture_" + shard + "(id,userId,spaceId,isDelete) VALUES(?,?,13,0)", uploader, uploader);
            }
            db.update("""
                    INSERT INTO asset(id,kind,origin,ownerUserId,spaceId,pictureId,status,capturedAt) VALUES
                    (31,'IMAGE','CLOUD',22,13,22,'PENDING',CURRENT_TIMESTAMP),
                    (32,'IMAGE','CLOUD',23,13,23,'FAILED',CURRENT_TIMESTAMP)
                    """);
            var routed = YamlShardingSphereDataSourceFactory.createDataSource(
                    Map.of("primary", physical), rules.getBytes(StandardCharsets.UTF_8));
            try (var connectionPool = (AutoCloseable) routed) {
                var routing = new WorkspacePictureRouting(new JdbcTemplate(routed), "jdbc:shardingsphere:classpath:" + path);
                var config = new Configuration(new Environment(mode, new JdbcTransactionFactory(), routed));
                config.addMapper(WorkspaceSummaryMapper.class);
                try (var session = new SqlSessionFactoryBuilder().build(config).openSession()) {
                    var reader = new WorkspaceSummaryService(session.getMapper(WorkspaceSummaryMapper.class),
                            authorization, routing, recall);
                    for (long user : List.of(11L, 90L)) {
                        var result = reader.summarize(AuthorizationSubject.user(user));
                        assertThat(result.complete()).isTrue();
                        assertThat(result.spaces()).extracting(WorkspaceSummary.Space::spaceId)
                                .containsExactlyElementsOf(user == 11 ? List.of("12","13","17") : List.of("13","12","17"));
                        assertThat(result.spaces()).filteredOn(row -> row.spaceId().equals("13")).singleElement()
                                .isEqualTo(new WorkspaceSummary.Space("13", user == 11 ? "joined" : "owned",
                                        user == 90, 2, 0, 1, 1, 0));
                    }
                }
            }
        }
    }
}
