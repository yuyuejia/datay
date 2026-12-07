package com.data.datafusion.service.etl;

import com.data.datafusion.security.TenantContext;
import com.data.datafusion.service.FileStorageConfigService;
import com.data.datafusion.service.FileStorageConfigService.FileStorageConfig;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 「文档输入」组件翻译器。
 *
 * <p>设计器侧只保存文件管理中的相对路径；翻译器负责补齐本地 / MinIO 存储参数，
 * 并把相对路径转换为 {@code tenants/{code}/...} 的物理路径，与
 * {@link com.data.datafusion.config.DelegatingFileStorageStrategy} 保持一致。
 */
@Component
public class DocumentInputNodeTranslator implements ETLNodeTranslator {

    public static final String COMPONENT_TYPE = "DocumentInput";
    public static final String TARGET_COMPONENT = "DocumentInput";

    private static final String DEFAULT_TENANT = "default";

    private final FileStorageConfigService fileStorageConfigService;

    public DocumentInputNodeTranslator(FileStorageConfigService fileStorageConfigService) {
        this.fileStorageConfigService = fileStorageConfigService;
    }

    @Override
    public String supportedType() {
        return COMPONENT_TYPE;
    }

    @Override
    public void translate(ETLNodeTranslationContext context) {
        Map<String, Object> unit = context.getUnit();
        unit.put(".name", TARGET_COMPONENT);

        String rawPath = firstNonBlank(context.getConfigString("sourcePath", null), context.getConfigString("source", null));
        if (rawPath == null || rawPath.trim().isEmpty()) {
            throw new IllegalArgumentException("文档输入组件未选择文件或目录");
        }
        String relativePath = rawPath.trim();

        FileStorageConfig storage = fileStorageConfigService.getConfig();
        unit.put("sourcePath", relativePath);
        unit.put("storagePath", toTenantPath(relativePath));
        unit.put("storageType", storage.type);
        unit.put("pathKind", firstNonBlank(context.getConfigString("pathKind", null), "FILE"));
        unit.put("recursive", getBoolean(context, "recursive", true));
        putIfPresent(context, unit, "fileExtensions");
        putIfPresent(context, unit, "maxFiles");
        putIfPresent(context, unit, "format");
        putIfPresent(context, unit, "encoding");
        putIfPresent(context, unit, "maxSizeMb");
        putIfPresent(context, unit, "docId");
        putIfPresent(context, unit, "title");
        copyOutputFields(context, unit);

        if ("minio".equalsIgnoreCase(storage.type)) {
            unit.put("minioEndpoint", storage.minioEndpoint);
            unit.put("minioAccessKey", storage.minioAccessKey);
            unit.put("minioSecretKey", storage.minioSecretKey);
            unit.put("minioBucketName", storage.minioBucketName);
        } else {
            unit.put("localBasePath", storage.localBasePath);
        }
    }

    private static void copyOutputFields(ETLNodeTranslationContext context, Map<String, Object> unit) {
        putIfPresent(context, unit, "contentField");
        putIfPresent(context, unit, "docIdField");
        putIfPresent(context, unit, "titleField");
        putIfPresent(context, unit, "sourceField");
        putIfPresent(context, unit, "mimeTypeField");
    }

    private static void putIfPresent(ETLNodeTranslationContext context, Map<String, Object> unit, String key) {
        Object value = context.getConfig().get(key);
        if (value != null && !"".equals(value)) {
            unit.put(key, value);
        }
    }

    private static boolean getBoolean(ETLNodeTranslationContext context, String key, boolean defaultValue) {
        Object value = context.getConfig().get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean booleanValue) {
            return booleanValue;
        }
        return Boolean.parseBoolean(String.valueOf(value).trim());
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    /**
     * 与 {@link com.data.datafusion.config.DelegatingFileStorageStrategy} 保持一致。
     */
    private static String toTenantPath(String path) {
        String prefix = tenantPrefix();
        String normalized = normalizePath(path);
        if (normalized.isEmpty()) {
            return prefix;
        }
        String marker = prefix + "/";
        int index = normalized.lastIndexOf(marker);
        if (index >= 0) {
            normalized = normalized.substring(index + marker.length());
        } else if (normalized.equals(prefix)) {
            return prefix;
        }
        return prefix + "/" + normalized;
    }

    private static String normalizePath(String path) {
        if (path == null) {
            return "";
        }
        String normalized = path.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized;
    }

    private static String tenantPrefix() {
        String code = TenantContext.getTenantCode();
        if (code == null || code.isEmpty()) {
            Long id = TenantContext.getTenantId();
            if (id != null) {
                code = String.valueOf(id);
            }
        }
        if (code == null || code.isEmpty()) {
            code = DEFAULT_TENANT;
        }
        return "tenants/" + code;
    }
}
