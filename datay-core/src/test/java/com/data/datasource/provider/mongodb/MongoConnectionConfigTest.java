package com.data.datasource.provider.mongodb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.mongodb.ConnectionString;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MongoConnectionConfigTest {

    @Test
    void prefersUrlDatabaseOverStandaloneSchema() {
        ConnectionString connectionString = new ConnectionString("mongodb://user:pass@localhost:27017/app?authSource=admin");
        assertEquals("app", MongoConnection.resolveDefaultDatabase(connectionString, "old_schema"));
    }

    @Test
    void fallsBackToStandaloneSchemaWhenUrlHasNoDatabase() {
        ConnectionString connectionString = new ConnectionString("mongodb://localhost:27017");
        assertEquals("old_schema", MongoConnection.resolveDefaultDatabase(connectionString, "old_schema"));
        assertNull(MongoConnection.resolveDefaultDatabase(connectionString, "  "));
    }

    @Test
    void resolvesAuthSourcePriority() {
        assertEquals(
            "explicit",
            MongoConnection.resolveAuthSource(
                Map.of("authSource", "explicit"),
                "mongodb://u:p@localhost/app?authSource=admin",
                "app"
            )
        );
        assertEquals(
            "admin",
            MongoConnection.resolveAuthSource(
                Map.of(),
                "mongodb://u:p@localhost/app?authSource=admin",
                "app"
            )
        );
        assertEquals(
            "app",
            MongoConnection.resolveAuthSource(Map.of(), "mongodb://u:p@localhost/app", "app")
        );
        assertEquals(
            "admin",
            MongoConnection.resolveAuthSource(Map.of(), "mongodb://u:p@localhost", "")
        );
    }

    @Test
    void extractsDecodedUriOptionCaseInsensitively() {
        assertEquals(
            "admin db",
            MongoConnection.extractUriOption("mongodb://localhost/app?retryWrites=true&authsource=admin%20db", "authSource")
        );
        assertNull(MongoConnection.extractUriOption("mongodb://localhost/app", "authSource"));
    }
}
