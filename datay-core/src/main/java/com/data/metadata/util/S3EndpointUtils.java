package com.data.metadata.util;

import java.util.Locale;

/**
 * 归一化 DuckDB S3 Secret 的端点与 TLS 配置。
 *
 * <p>DuckDB 的 S3 {@code ENDPOINT} 只接受 {@code host[:port]}，协议由 {@code USE_SSL} 控制。
 * 当用户填写的 endpoint 显式携带 {@code http://} / {@code https://} 时，以端点协议为准推导
 * {@code USE_SSL}，避免与独立的 {@code s3.use_ssl} 默认值产生冲突。</p>
 */
public final class S3EndpointUtils {

    private S3EndpointUtils() {}

    public record NormalizedEndpoint(String endpoint, Boolean useSsl) {}

    public static NormalizedEndpoint normalize(String endpoint, String useSslValue) {
        String normalized = endpoint == null ? "" : endpoint.trim();
        Boolean schemeSsl = null;
        if (normalized.regionMatches(true, 0, "https://", 0, 8)) {
            normalized = normalized.substring(8);
            schemeSsl = Boolean.TRUE;
        } else if (normalized.regionMatches(true, 0, "http://", 0, 7)) {
            normalized = normalized.substring(7);
            schemeSsl = Boolean.FALSE;
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }

        Boolean useSsl = schemeSsl;
        if (useSsl == null && useSslValue != null && !useSslValue.trim().isEmpty()) {
            String value = useSslValue.trim().toLowerCase(Locale.ROOT);
            if ("true".equals(value) || "1".equals(value) || "yes".equals(value)) {
                useSsl = Boolean.TRUE;
            } else if ("false".equals(value) || "0".equals(value) || "no".equals(value)) {
                useSsl = Boolean.FALSE;
            }
        }
        return new NormalizedEndpoint(normalized, useSsl);
    }
}
