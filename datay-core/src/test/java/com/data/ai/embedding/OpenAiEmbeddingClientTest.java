package com.data.ai.embedding;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OpenAiEmbeddingClientTest {

    private TestEmbeddingServer server;

    @BeforeEach
    void startServer() throws Exception {
        server = new TestEmbeddingServer();
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    @Test
    void embedsInBatchesAndRestoresIndexOrder() {
        EmbeddingClientConfig config = config();
        config.setBatchSize(2);
        OpenAiEmbeddingClient client = new OpenAiEmbeddingClient(config);
        try {
            List<float[]> vectors = client.embedAll(List.of("a", "b", "c"));
            assertEquals(3, vectors.size());
            assertEquals(4, client.dimensions());
            assertEquals(2, server.batchSizes().size());
            assertEquals(2, server.batchSizes().get(0));
            assertEquals(1, server.batchSizes().get(1));
            assertArrayEquals(new float[] { 1, 2, 3, 4 }, vectors.get(0));
            assertArrayEquals(new float[] { 2, 3, 4, 5 }, vectors.get(1));
            assertArrayEquals(new float[] { 1, 2, 3, 4 }, vectors.get(2));
            assertEquals("Bearer test-key", server.lastAuthorization());
        } finally {
            client.close();
        }
    }

    @Test
    void retriesOnServerError() {
        EmbeddingClientConfig config = config();
        config.setRetryCount(2);
        config.setRetryIntervalMillis(1);
        server.setFailFirst(1);
        OpenAiEmbeddingClient client = new OpenAiEmbeddingClient(config);
        try {
            List<float[]> vectors = client.embedAll(List.of("retry"));
            assertEquals(1, vectors.size());
            assertEquals(2, server.requests());
        } finally {
            client.close();
        }
    }

    @Test
    void validatesConfiguredDimension() {
        EmbeddingClientConfig config = config();
        config.setDimensions(3);
        OpenAiEmbeddingClient client = new OpenAiEmbeddingClient(config);
        try {
            assertThrows(IllegalStateException.class, () -> client.embed("dimension mismatch"));
        } finally {
            client.close();
        }
    }

    @Test
    void normalizesVectorWhenConfigured() {
        server.setFixedVector(new float[] { 3f, 4f });
        EmbeddingClientConfig config = config();
        config.setNormalize(true);
        OpenAiEmbeddingClient client = new OpenAiEmbeddingClient(config);
        try {
            float[] vector = client.embed("normalize");
            assertEquals(2, vector.length);
            assertEquals(0.6f, vector[0], 0.0001f);
            assertEquals(0.8f, vector[1], 0.0001f);
        } finally {
            client.close();
        }
    }

    @Test
    void allowsLocalServiceWithoutApiKey() {
        EmbeddingClientConfig config = config();
        config.setApiKey("");
        OpenAiEmbeddingClient client = new OpenAiEmbeddingClient(config);
        try {
            assertTrue(client.available());
            assertEquals(1, client.embedAll(List.of("local")).size());
        } finally {
            client.close();
        }
    }

    private EmbeddingClientConfig config() {
        EmbeddingClientConfig config = new EmbeddingClientConfig();
        config.setBaseUrl(server.url());
        config.setApiKey("test-key");
        config.setModel("test-model");
        config.setTimeoutSeconds(5);
        config.setRetryCount(1);
        config.setRetryIntervalMillis(1);
        return config;
    }
}
