package com.data.job.component;

import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.common.config.SaslConfigs;
import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class KafkaSaslConfigTest {

    @Test
    public void testPlaintextDoesNotAddSaslProperties() {
        Properties props = new Properties();

        KafkaSaslConfig.apply(props, null, null, null, null);

        assertEquals("PLAINTEXT", props.getProperty(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG));
        assertFalse(props.containsKey(SaslConfigs.SASL_MECHANISM));
        assertFalse(props.containsKey(SaslConfigs.SASL_JAAS_CONFIG));
    }

    @Test
    public void testSaslPlainConfiguration() {
        Properties props = new Properties();

        KafkaSaslConfig.apply(props, "SASL_PLAINTEXT", "PLAIN", "alice", "secret");

        assertEquals("SASL_PLAINTEXT", props.getProperty(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG));
        assertEquals("PLAIN", props.getProperty(SaslConfigs.SASL_MECHANISM));
        assertEquals(
            "org.apache.kafka.common.security.plain.PlainLoginModule required "
                + "username=\"alice\" password=\"secret\";",
            props.getProperty(SaslConfigs.SASL_JAAS_CONFIG)
        );
    }

    @Test
    public void testSaslScramSha512Configuration() {
        Properties props = new Properties();

        KafkaSaslConfig.apply(props, "sasl_ssl", "scram-sha-512", "alice", "secret");

        assertEquals("SASL_SSL", props.getProperty(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG));
        assertEquals("SCRAM-SHA-512", props.getProperty(SaslConfigs.SASL_MECHANISM));
        assertEquals(
            "org.apache.kafka.common.security.scram.ScramLoginModule required "
                + "username=\"alice\" password=\"secret\";",
            props.getProperty(SaslConfigs.SASL_JAAS_CONFIG)
        );
    }

    @Test
    public void testSaslRequiresUsername() {
        Properties props = new Properties();

        IllegalArgumentException ex = assertThrows(
            IllegalArgumentException.class,
            () -> KafkaSaslConfig.apply(props, "SASL_PLAINTEXT", "PLAIN", "  ", "secret")
        );
        assertTrue(ex.getMessage().contains("用户名"));
    }

    @Test
    public void testSaslRequiresPassword() {
        Properties props = new Properties();

        IllegalArgumentException ex = assertThrows(
            IllegalArgumentException.class,
            () -> KafkaSaslConfig.apply(props, "SASL_PLAINTEXT", "PLAIN", "alice", "")
        );
        assertTrue(ex.getMessage().contains("密码"));
    }

    @Test
    public void testInvalidSecurityProtocolIsRejected() {
        Properties props = new Properties();

        assertThrows(
            IllegalArgumentException.class,
            () -> KafkaSaslConfig.apply(props, "SSL", "PLAIN", "alice", "secret")
        );
    }

    @Test
    public void testInvalidSaslMechanismIsRejected() {
        Properties props = new Properties();

        assertThrows(
            IllegalArgumentException.class,
            () -> KafkaSaslConfig.apply(props, "SASL_PLAINTEXT", "GSSAPI", "alice", "secret")
        );
    }

    @Test
    public void testJaasValuesAreEscaped() {
        String jaas = KafkaSaslConfig.buildJaasConfig("PLAIN", "a\"b\\c", "p\"w\\d");

        assertEquals(
            "org.apache.kafka.common.security.plain.PlainLoginModule required "
                + "username=\"a\\\"b\\\\c\" password=\"p\\\"w\\\\d\";",
            jaas
        );
    }

    @Test
    public void testNewlineInCredentialsIsRejected() {
        assertThrows(
            IllegalArgumentException.class,
            () -> KafkaSaslConfig.buildJaasConfig("PLAIN", "alice", "line1\nline2")
        );
    }
}
