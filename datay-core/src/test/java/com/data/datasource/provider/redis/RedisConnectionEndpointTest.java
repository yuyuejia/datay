package com.data.datasource.provider.redis;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.data.job.DatasourceInfo;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

class RedisConnectionEndpointTest {

    @Test
    void prefersExplicitPortFromCustomUrlOverStandalonePortField() throws Exception {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("REDIS");
        info.setUrl("redis://redis.internal:16379/2");
        info.setHostname("127.0.0.1");
        info.setPort("6379");
        info.setDbschema("5");

        Object endpoint = resolveEndpoint(info);
        assertEquals("redis://redis.internal:16379", address(endpoint));
        assertEquals(2, database(endpoint));
    }

    @Test
    void usesDefaultPortWhenCustomUrlHasNoExplicitPort() throws Exception {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("REDIS");
        info.setUrl("redis://redis.internal/2");
        info.setPort("16379");

        Object endpoint = resolveEndpoint(info);
        assertEquals("redis://redis.internal:6379", address(endpoint));
        assertEquals(2, database(endpoint));
    }

    @Test
    void usesStandalonePortWhenNoUrlConfigured() throws Exception {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("REDIS");
        info.setHostname("redis.internal");
        info.setPort("16379");
        info.setDbschema("4");

        Object endpoint = resolveEndpoint(info);
        assertEquals("redis://redis.internal:16379", address(endpoint));
        assertEquals(4, database(endpoint));
    }

    @Test
    void usesDefaultPortAndDatabaseWhenNeitherUrlNorFieldsSpecifyThem() throws Exception {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("REDIS");
        info.setHostname("redis.internal");

        Object endpoint = resolveEndpoint(info);
        assertEquals("redis://redis.internal:6379", address(endpoint));
        assertEquals(0, database(endpoint));
    }

    @Test
    void keepsRedissSchemeFromCustomUrl() throws Exception {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("REDIS");
        info.setUrl("rediss://redis.internal:16379/1");
        info.setPort("6379");

        Object endpoint = resolveEndpoint(info);
        assertEquals("rediss://redis.internal:16379", address(endpoint));
        assertEquals(1, database(endpoint));
    }

    @Test
    void fallsBackToStandaloneDatabaseWhenUrlOmitsDbIndex() throws Exception {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("REDIS");
        info.setUrl("redis://redis.internal:16379");
        info.setDbschema("6");

        Object endpoint = resolveEndpoint(info);
        assertEquals(6, database(endpoint));
    }

    private static Object resolveEndpoint(DatasourceInfo info) throws Exception {
        Method method = RedisConnection.class.getDeclaredMethod("resolveEndpoint", DatasourceInfo.class);
        method.setAccessible(true);
        return method.invoke(null, info);
    }

    private static String address(Object endpoint) throws Exception {
        Method method = endpoint.getClass().getDeclaredMethod("address");
        method.setAccessible(true);
        return (String) method.invoke(endpoint);
    }

    private static int database(Object endpoint) throws Exception {
        Method method = endpoint.getClass().getDeclaredMethod("database");
        method.setAccessible(true);
        return (int) method.invoke(endpoint);
    }
}
