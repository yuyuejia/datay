package com.data.job.component;

import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.common.config.SaslConfigs;

import java.util.Locale;
import java.util.Properties;

/**
 * Kafka SASL 认证配置工具。
 *
 * <p>把组件表单中的安全协议、SASL 机制、用户名和密码转换为 Kafka client 的
 * {@code security.protocol}、{@code sasl.mechanism}、{@code sasl.jaas.config} 属性。
 */
final class KafkaSaslConfig {

    private static final String PROTOCOL_PLAINTEXT = "PLAINTEXT";
    private static final String PROTOCOL_SASL_PLAINTEXT = "SASL_PLAINTEXT";
    private static final String PROTOCOL_SASL_SSL = "SASL_SSL";

    private static final String MECHANISM_PLAIN = "PLAIN";
    private static final String MECHANISM_SCRAM_SHA_256 = "SCRAM-SHA-256";
    private static final String MECHANISM_SCRAM_SHA_512 = "SCRAM-SHA-512";

    private static final String PLAIN_LOGIN_MODULE = "org.apache.kafka.common.security.plain.PlainLoginModule";
    private static final String SCRAM_LOGIN_MODULE = "org.apache.kafka.common.security.scram.ScramLoginModule";

    private KafkaSaslConfig() {}

    /**
     * 根据认证配置写入 Kafka client 属性。
     *
     * @param props            Kafka client 属性
     * @param securityProtocol 安全协议，空值按 PLAINTEXT 处理
     * @param saslMechanism    SASL 机制，空值按 PLAIN 处理
     * @param username         SASL 用户名
     * @param password         SASL 密码
     */
    static void apply(
        Properties props,
        String securityProtocol,
        String saslMechanism,
        String username,
        String password
    ) {
        String protocol = normalizeSecurityProtocol(securityProtocol);
        props.put(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, protocol);
        if (!protocol.startsWith("SASL")) {
            return;
        }

        String mechanism = normalizeSaslMechanism(saslMechanism);
        String resolvedUsername = username == null ? "" : username.trim();
        if (resolvedUsername.isEmpty()) {
            throw new IllegalArgumentException("Kafka SASL 认证缺少用户名（username）");
        }
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Kafka SASL 认证缺少密码（password）");
        }

        props.put(SaslConfigs.SASL_MECHANISM, mechanism);
        props.put(SaslConfigs.SASL_JAAS_CONFIG, buildJaasConfig(mechanism, resolvedUsername, password));
    }

    /**
     * 规范化安全协议，空值默认 PLAINTEXT，非法值直接报错。
     */
    static String normalizeSecurityProtocol(String value) {
        if (value == null || value.trim().isEmpty()) {
            return PROTOCOL_PLAINTEXT;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (
            PROTOCOL_PLAINTEXT.equals(normalized) ||
            PROTOCOL_SASL_PLAINTEXT.equals(normalized) ||
            PROTOCOL_SASL_SSL.equals(normalized)
        ) {
            return normalized;
        }
        throw new IllegalArgumentException(
            "不支持的 Kafka 安全协议: " + value + "，可选值: PLAINTEXT、SASL_PLAINTEXT、SASL_SSL"
        );
    }

    /**
     * 规范化 SASL 机制，空值默认 PLAIN，非法值直接报错。
     */
    static String normalizeSaslMechanism(String value) {
        if (value == null || value.trim().isEmpty()) {
            return MECHANISM_PLAIN;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (
            MECHANISM_PLAIN.equals(normalized) ||
            MECHANISM_SCRAM_SHA_256.equals(normalized) ||
            MECHANISM_SCRAM_SHA_512.equals(normalized)
        ) {
            return normalized;
        }
        throw new IllegalArgumentException(
            "不支持的 Kafka SASL 机制: " + value + "，可选值: PLAIN、SCRAM-SHA-256、SCRAM-SHA-512"
        );
    }

    /**
     * 生成 {@code sasl.jaas.config}，PLAIN 与 SCRAM 使用不同的 LoginModule。
     */
    static String buildJaasConfig(String mechanism, String username, String password) {
        String normalizedMechanism = normalizeSaslMechanism(mechanism);
        String loginModule = MECHANISM_PLAIN.equals(normalizedMechanism)
            ? PLAIN_LOGIN_MODULE
            : SCRAM_LOGIN_MODULE;
        return loginModule +
            " required username=\"" + escapeJaasValue(username) +
            "\" password=\"" + escapeJaasValue(password) + "\";";
    }

    /**
     * 转义 JAAS 配置值。反斜杠和双引号必须转义；换行会破坏配置结构，直接拒绝。
     */
    private static String escapeJaasValue(String value) {
        if (value == null) {
            return "";
        }
        if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("Kafka SASL 用户名或密码不能包含换行符");
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
