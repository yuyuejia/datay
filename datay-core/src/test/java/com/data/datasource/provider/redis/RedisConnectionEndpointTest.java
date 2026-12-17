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

        Object endpoint = resolveEndpoint(info);
        assertEquals("redis://redis.internal:16379", address(endpoint));
    }

    @Test
    void fallsBackToStandalonePortWhenUrlHasNoExplicitPort() throws Exception {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("REDIS");
        info.setUrl("redis://redis.internal/2");
        info.setPort("16379");

        Object endpoint = resolveEndpoint(info);
        assertEquals("redis://redis.internal:16379", address(endpoint));
    }

    @Test
    void usesDefaultPortWhenNeitherUrlNorFieldSpecifiesPort() throws Exception {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("REDIS");
        info.setUrl("redis://redis.internal/2");

        Object endpoint = resolveEndpoint(info);
        assertEquals("redis://redis.internal:6379", address(endpoint));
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
}
