package com.data.job.component;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.data.job.DebugResult;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 需要 SASL 认证的 Kafka 集成测试。
 *
 * <p>通过环境变量启用：
 * <ul>
 *   <li>{@code KAFKA_SASL_IT_BROKERS}：必填，SASL 集群地址；</li>
 *   <li>{@code KAFKA_SASL_IT_USERNAME}：用户名，默认 {@code datay}；</li>
 *   <li>{@code KAFKA_SASL_IT_PASSWORD}：密码，默认 {@code datay-secret}；</li>
 *   <li>{@code KAFKA_SASL_IT_PROTOCOL}：安全协议，默认 {@code SASL_PLAINTEXT}；</li>
 *   <li>{@code KAFKA_SASL_IT_MECHANISM}：SASL 机制，默认 {@code PLAIN}。</li>
 * </ul>
 */
@EnabledIfEnvironmentVariable(named = "KAFKA_SASL_IT_BROKERS", matches = ".+")
public class KafkaSaslIntegrationTest extends ComponentTestBase {

    private final String brokers = System.getenv("KAFKA_SASL_IT_BROKERS");
    private final String username = envOrDefault("KAFKA_SASL_IT_USERNAME", "datay");
    private final String password = envOrDefault("KAFKA_SASL_IT_PASSWORD", "datay-secret");
    private final String securityProtocol = envOrDefault("KAFKA_SASL_IT_PROTOCOL", "SASL_PLAINTEXT");
    private final String saslMechanism = envOrDefault("KAFKA_SASL_IT_MECHANISM", "PLAIN");

    @Test
    @Timeout(120000)
    public void testProducerAndConsumerWithSasl() throws Exception {
        String topic = "datay-sasl-it-" + UUID.randomUUID();
        createTopic(topic);

        // 生产组件使用 SASL 认证写入消息
        KafkaProducerComponent producer = new KafkaProducerComponent();
        initComponent(producer, "kafka-sasl-producer", "KafkaProducer");
        producer.setBootstrapServers(brokers);
        producer.setTopic(topic);
        producer.setSecurityProtocol(securityProtocol);
        producer.setSaslMechanism(saslMechanism);
        producer.setUsername(username);
        producer.setPassword(password);

        FlowFile flowFile = new FlowFile();
        JSONArray array = JSON.parseArray("[{\"deviceId\":\"d-1\",\"temperature\":23.5}]");
        flowFile.setJsonArray(array);

        assertDoesNotThrow(() -> producer.execute(flowFile), "生产组件应能通过 SASL 认证写入 Kafka");

        List<ConsumerRecord<String, String>> records = consume(topic, 1);
        assertEquals(1, records.size(), "应能使用 SASL 认证消费到生产组件写入的消息");
        assertEquals("d-1", JSON.parseObject(records.get(0).value()).getString("deviceId"));

        // 消费组件使用 SASL 认证读取消息
        String consumerId = "kafka-sasl-consumer";
        ExecutionContext context = new ExecutionContext();
        context.setJobInstanceCode(consumerId + "-instance");
        context.setJobCode(consumerId + "-job");
        context.setDebugMode(true);

        KafkaConsumerComponent consumer = new KafkaConsumerComponent();
        consumer.setBootstrapServers(brokers);
        consumer.setTopic(topic);
        consumer.setGroupId("datay-sasl-" + UUID.randomUUID());
        consumer.setAutoOffsetReset("earliest");
        consumer.setBatchSize(10);
        consumer.setConsumerTimeoutMs(2000);
        consumer.setConnectionTimeoutMs(5000);
        consumer.setSecurityProtocol(securityProtocol);
        consumer.setSaslMechanism(saslMechanism);
        consumer.setUsername(username);
        consumer.setPassword(password);
        consumer.setId(consumerId);
        consumer.setName("KafkaConsumer");
        consumer.setContext(context);
        consumer.setTaskLogger(new TaskLogger(consumerId + "-job", consumerId + "-instance"));
        consumer.setActiveThreads(new AtomicInteger(1));

        assertDoesNotThrow(() -> consumer.execute(new FlowFile()), "消费组件应能通过 SASL 认证读取 Kafka");

        DebugResult result = context.getDebugResults().get(consumerId);
        assertNotNull(result, "调试模式应采集到真实 Kafka 消息");
        assertEquals(1, result.getRows().size());
        assertTrue(result.getColumns().contains("deviceId"));
    }

    @Test
    @Timeout(120000)
    public void testWrongPasswordFailsAuthentication() {
        String topic = "datay-sasl-bad-" + UUID.randomUUID();
        KafkaProducerComponent producer = new KafkaProducerComponent();
        initComponent(producer, "kafka-sasl-bad-producer", "KafkaProducer");
        producer.setBootstrapServers(brokers);
        producer.setTopic(topic);
        producer.setSecurityProtocol(securityProtocol);
        producer.setSaslMechanism(saslMechanism);
        producer.setUsername(username);
        producer.setPassword("wrong-password");
        producer.setSendTimeoutMs(3000);

        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(JSON.parseArray("[{\"deviceId\":\"d-bad\"}]"));

        assertThrows(RuntimeException.class, () -> producer.execute(flowFile), "错误密码不应通过 Kafka 认证");
    }

    private List<ConsumerRecord<String, String>> consume(String topic, int expected) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "datay-sasl-verify-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        KafkaSaslConfig.apply(props, securityProtocol, saslMechanism, username, password);

        List<ConsumerRecord<String, String>> records = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(Collections.singletonList(topic));
            long deadline = System.currentTimeMillis() + 30000;
            while (records.size() < expected && System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, String> polled = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, String> record : polled) {
                    records.add(record);
                }
            }
        }
        return records;
    }

    private void createTopic(String topic) throws Exception {
        Properties props = new Properties();
        props.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, brokers);
        props.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 10000);
        KafkaSaslConfig.apply(props, securityProtocol, saslMechanism, username, password);
        try (AdminClient admin = AdminClient.create(props)) {
            admin.createTopics(Collections.singletonList(new NewTopic(topic, 1, (short) 1)))
                .all()
                .get(15, TimeUnit.SECONDS);
        }
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.trim().isEmpty() ? defaultValue : value.trim();
    }
}
