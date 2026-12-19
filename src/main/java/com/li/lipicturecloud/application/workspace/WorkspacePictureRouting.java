package com.li.lipicturecloud.application.workspace;

import com.li.lipicturecloud.sharding.DynamicPictureShardingAlgorithm;
import org.apache.shardingsphere.driver.jdbc.core.connection.ShardingSphereConnection;
import org.apache.shardingsphere.sharding.api.config.strategy.sharding.ComplexShardingStrategyConfiguration;
import org.apache.shardingsphere.sharding.api.config.strategy.sharding.StandardShardingStrategyConfiguration;
import org.apache.shardingsphere.sharding.rule.ShardingRule;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Set;

/** 读取当前事务连接的实际规则。只决定 IN 如何分组，物理表仍由 ShardingSphere 选择。 */
@Component
public class WorkspacePictureRouting {
    private final JdbcTemplate jdbc;
    private final boolean shardingExpected;

    public WorkspacePictureRouting(JdbcTemplate jdbc, @Value("${spring.datasource.url:}") String url) {
        this.jdbc = jdbc;
        this.shardingExpected = url.startsWith("jdbc:shardingsphere:");
    }

    public int groupCount() {
        return jdbc.execute((ConnectionCallback<Integer>) connection -> {
            if (!connection.isWrapperFor(ShardingSphereConnection.class)) {
                if (shardingExpected) throw new IllegalStateException("Cannot inspect picture routing");
                return 1;
            }
            var routed = connection.unwrap(ShardingSphereConnection.class);
            var database = routed.getContextManager().getDatabase(routed.getCurrentDatabaseName());
            var rule = database.getRuleMetaData().findSingleRule(ShardingRule.class)
                    .orElseThrow(() -> new IllegalStateException("Missing picture routing"));
            var table = rule.getShardingTable("picture");
            var strategy = rule.getTableShardingStrategyConfiguration(table);
            // 静态按上传者路由。无 userId 条件时由中间件覆盖所有上传者所在片。
            if (strategy instanceof StandardShardingStrategyConfiguration standard
                    && "userId".equals(standard.getShardingColumn())) return 1;

            if (strategy instanceof ComplexShardingStrategyConfiguration complex
                    && "spaceId,userId".equals(complex.getShardingColumns())) {
                var algorithm = rule.getConfiguration().getShardingAlgorithms().get(complex.getShardingAlgorithmName());
                if (algorithm != null && "CLASS_BASED".equals(algorithm.getType())
                        && DynamicPictureShardingAlgorithm.class.getName().equals(algorithm.getProps().getProperty("algorithmClassName"))
                        && table.getActualDataSourceNames().size() == 1) {
                    Set<Integer> suffixes = new HashSet<>();
                    var nodes = table.getActualDataNodes();
                    for (var node : nodes) {
                        String name = node.getTableName();
                        int suffix = Integer.parseInt(name.substring(name.lastIndexOf('_') + 1));
                        if (suffix < 0 || suffix >= nodes.size() || !name.endsWith("_" + suffix)
                                || !suffixes.add(suffix)) throw new IllegalStateException("Invalid picture shard suffix");
                    }
                    if (!nodes.isEmpty()) return nodes.size();
                }
            }
            throw new IllegalStateException("Unrecognized picture routing");
        });
    }
}
