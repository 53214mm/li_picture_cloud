package com.li.lipicturecloud.infrastructure.persistence.device;

import com.li.lipicturecloud.application.recall.IndexedSegment;
import com.li.lipicturecloud.domain.recall.AssetOrigin;
import com.li.lipicturecloud.infrastructure.recall.PgRecallIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named="RECALL_PG_URL",matches=".+")
class PgDeviceIndexSweeperTest {
    @Test void onlyDeviceRowsArePagedAndChecked() throws Exception {
        try (var conn = DriverManager.getConnection(System.getenv("RECALL_PG_URL"),
                System.getenv().getOrDefault("PGVECTOR_USERNAME","postgres"), System.getenv("PGVECTOR_PASSWORD"))) {
            conn.setAutoCommit(false);
            try {
                var jdbc = new JdbcTemplate(new SingleConnectionDataSource(conn,true));
                var reader = new PgDeviceIndexSweeper(jdbc);
                var pg = new PgRecallIndex(jdbc);
                long id = -com.baomidou.mybatisplus.core.toolkit.IdWorker.getId();
                var vec = new float[1024];
                vec[0]=1;
                pg.upsert(List.of(
                        new IndexedSegment(id,id,AssetOrigin.DEVICE,7L,null,Instant.EPOCH,Set.of(),vec,vec),
                        new IndexedSegment(id+1,id+1,AssetOrigin.CLOUD,null,4L,Instant.EPOCH,Set.of(),vec,vec),
                        new IndexedSegment(id+2,id+2,AssetOrigin.DEVICE,7L,null,Instant.EPOCH,Set.of(),vec,vec)));
                assertThat(reader.page(id-1,2)).containsExactly(id,id+2);
                assertThat(reader.page(id,1)).containsExactly(id+2);
                assertThat(reader.existing(List.of(id,id+1,id+2))).containsExactlyInAnyOrder(id,id+2);
                assertThat(reader.existing(List.of())).isEmpty();
            } finally {
                conn.rollback();
            }
        }
    }
}
