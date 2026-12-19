package com.data.metadata.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class S3EndpointUtilsTest {

    @Test
    void derivesUseSslFromEndpointScheme() {
        S3EndpointUtils.NormalizedEndpoint https = S3EndpointUtils.normalize("HTTPS://minio.example.com:9000/", "false");
        assertEquals("minio.example.com:9000", https.endpoint());
        assertTrue(https.useSsl());

        S3EndpointUtils.NormalizedEndpoint http = S3EndpointUtils.normalize("http://minio:9000", "true");
        assertEquals("minio:9000", http.endpoint());
        assertFalse(http.useSsl());
    }

    @Test
    void fallsBackToUseSslParameterWhenEndpointHasNoScheme() {
        S3EndpointUtils.NormalizedEndpoint enabled = S3EndpointUtils.normalize("minio:9000", "true");
        assertEquals("minio:9000", enabled.endpoint());
        assertTrue(enabled.useSsl());

        S3EndpointUtils.NormalizedEndpoint disabled = S3EndpointUtils.normalize("minio:9000/", "false");
        assertEquals("minio:9000", disabled.endpoint());
        assertFalse(disabled.useSsl());
    }

    @Test
    void leavesUseSslUnsetWhenNeitherSchemeNorParameterSpecified() {
        S3EndpointUtils.NormalizedEndpoint result = S3EndpointUtils.normalize("minio:9000", null);
        assertEquals("minio:9000", result.endpoint());
        assertNull(result.useSsl());
    }
}
