package com.data.datasource.provider.redis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.datasource.QueryResult;
import com.data.job.DatasourceInfo;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Redis 连接参数优先级真实实例验证。
 *
 * <p>要求本机同时启动自定义端口实例和默认 6379 端口实例：</p>
 * <pre>
 * REDIS_IT_HOST=127.0.0.1 REDIS_IT_PORT=16379 REDIS_IT_DEFAULT_PORT=6379 \
 * mvn -pl datay-core -Dtest=RedisEndpointIntegrationTest test
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "REDIS_IT_HOST", matches = ".+")
class RedisEndpointIntegrationTest {

    private final String host = System.getenv("REDIS_IT_HOST");
    private final String customPort = System.getenv().getOrDefault("REDIS_IT_PORT", "16379");
    private final String defaultPort = System.getenv().getOrDefault("REDIS_IT_DEFAULT_PORT", "6379");

    @Test
    void explicitUrlPortAndDbPathOverrideStaleStandaloneFields() {
        String key = "datay:redis:it:" + UUID.randomUUID() + ":explicit";
        try (RedisConnection setup = new RedisConnection(info("redis://" + host + ":" + customPort + "/2", null, null))) {
            setup.client().getBucket(key).set("explicit-ok");
        }

        DatasourceInfo stale = info("redis://" + host + ":" + customPort + "/2", "stale.invalid", defaultPort);
        stale.setDbschema("9");
        try (RedisConnection connection = new RedisConnection(stale)) {
            assertTrue(connection.testConnection());
            assertEquals(2, connection.database());
            QueryResult result = connection.executeQuery("GET " + key, null, 10);
            assertEquals(1, result.getRows().size());
            assertEquals("explicit-ok", result.getRows().get(0).get("value"));
        }
    }

    @Test
    void urlWithoutPortUsesDefault6379InsteadOfStalePortField() {
        assumeTrue(canConnect(host, defaultPort), "默认端口 Redis 未启动，跳过");
        String key = "datay:redis:it:" + UUID.randomUUID() + ":default-port";
        try (RedisConnection defaultInstance = new RedisConnection(
            info("redis://" + host + ":" + defaultPort + "/0", null, null)
        )) {
            defaultInstance.client().getBucket(key).set("default-6379");
        }
        try (RedisConnection customInstance = new RedisConnection(
            info("redis://" + host + ":" + customPort + "/0", null, null)
        )) {
            customInstance.client().getBucket(key).set("custom-port");
        }

        DatasourceInfo stale = info("redis://" + host + "/0", null, customPort);
        try (RedisConnection connection = new RedisConnection(stale)) {
            assertEquals(0, connection.database());
            QueryResult result = connection.executeQuery("GET " + key, null, 10);
            assertEquals(1, result.getRows().size());
            assertEquals("default-6379", result.getRows().get(0).get("value"));
        }
    }

    @Test
    void urlWithoutDbPathFallsBackToStandaloneSchema() {
        assumeTrue(canConnect(host, defaultPort), "默认端口 Redis 未启动，跳过");
        String key = "datay:redis:it:" + UUID.randomUUID() + ":schema";
        try (RedisConnection setup = new RedisConnection(
            info("redis://" + host + ":" + defaultPort + "/3", null, null)
        )) {
            setup.client().getBucket(key).set("schema-3");
        }

        DatasourceInfo info = info("redis://" + host + ":" + defaultPort, null, customPort);
        info.setDbschema("3");
        try (RedisConnection connection = new RedisConnection(info)) {
            assertEquals(3, connection.database());
            QueryResult result = connection.executeQuery("GET " + key, null, 10);
            assertEquals(1, result.getRows().size());
            assertEquals("schema-3", result.getRows().get(0).get("value"));
        }
    }

    private static DatasourceInfo info(String url, String hostname, String port) {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("REDIS");
        info.setUrl(url);
        info.setHostname(hostname);
        info.setPort(port);
        info.setDbschema("0");
        return info;
    }

    private static boolean canConnect(String host, String port) {
        try (RedisConnection ignored = new RedisConnection(info("redis://" + host + ":" + port + "/0", null, null))) {
            return ignored.testConnection();
        } catch (Exception e) {
            return false;
        }
    }
}
