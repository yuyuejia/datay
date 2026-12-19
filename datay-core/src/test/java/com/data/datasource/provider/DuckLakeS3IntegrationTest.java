package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.job.DatasourceInfo;
import com.data.metadata.util.DBUtils;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.Result;
import io.minio.messages.Item;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * DuckLake + MinIO 真实 S3 集成验证：endpoint 显式带 {@code http://} 时，
 * 即使 {@code s3.use_ssl=true} 与之冲突，也应按 endpoint 协议归一化为非 SSL 连接并成功读写对象存储。
 */
@EnabledIfEnvironmentVariable(named = "MINIO_IT_ENDPOINT", matches = ".+")
class DuckLakeS3IntegrationTest {

    @Test
    void writesAndReadsDuckLakeDataOnMinioWithHttpEndpoint() throws Exception {
        String endpoint = System.getenv("MINIO_IT_ENDPOINT");
        String accessKey = envOrDefault("MINIO_IT_ACCESS_KEY", "datay");
        String secretKey = envOrDefault("MINIO_IT_SECRET_KEY", "datay12345");
        String bucket = envOrDefault("MINIO_IT_BUCKET", "datay-test");
        String prefix = "ducklake-it-" + System.nanoTime();
        Path base = Files.createTempDirectory("ducklake-minio-it");
        Path meta = base.resolve("meta.ducklake");
        Path localData = base.resolve("local-data");

        Map<String, String> extra = new HashMap<>();
        extra.put("s3.data_path", "s3://" + bucket + "/" + prefix);
        extra.put("s3.key_id", accessKey);
        extra.put("s3.secret", secretKey);
        extra.put("s3.endpoint", endpoint);
        extra.put("s3.url_style", "path");
        // 故意设置与 http:// endpoint 冲突的值，验证 endpoint 协议优先
        extra.put("s3.use_ssl", "true");

        DatasourceInfo info = new DatasourceInfo();
        info.setType("DUCKLAKE");
        info.setUrl("ducklake:" + meta);
        info.setExtraParams(extra);

        String scratchUrl = DBUtils.resolveDuckLakeJdbcUrl(info);
        try {
            try (Connection conn = DBUtils.getConnection(info); Statement stmt = conn.createStatement()) {
                stmt.execute("CREATE TABLE ducklake.main.minio_it (id INTEGER)");
                stmt.execute("INSERT INTO ducklake.main.minio_it VALUES (1), (2), (3)");
                stmt.execute("CALL ducklake_flush_inlined_data('ducklake')");
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM ducklake.main.minio_it")) {
                    assertTrue(rs.next());
                    assertEquals(3, rs.getInt(1));
                }
            }
            DBUtils.closePool(scratchUrl, null);
            assertFalse(Files.exists(localData), "数据应写入 S3 而非本地目录");

            MinioClient minio = MinioClient.builder().endpoint(endpoint).credentials(accessKey, secretKey).build();
            boolean foundObject = false;
            for (Result<Item> item : minio.listObjects(
                ListObjectsArgs.builder().bucket(bucket).prefix(prefix).recursive(true).build()
            )) {
                if (!item.get().isDir()) {
                    foundObject = true;
                    break;
                }
            }
            assertTrue(foundObject, "MinIO bucket 中应存在 DuckLake 写入的数据文件");

            // 重新建立连接，确保数据文件确实从 MinIO 读取
            try (Connection conn = DBUtils.getConnection(info); Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM ducklake.main.minio_it")) {
                assertTrue(rs.next());
                assertEquals(3, rs.getInt(1));
            }
        } finally {
            DBUtils.closePool(scratchUrl, null);
        }
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
