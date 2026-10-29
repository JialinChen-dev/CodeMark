package com.codemark.interaction.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Day31 唯一 Kafka 发送入口：只发不查、返回 void。
 * 调用方拿不到 Future，避免有人 .get() 把异步重新变同步。
 */
@Component
public class KafkaEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaEventPublisher.class);

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper json = buildJsonMapper();

    public KafkaEventPublisher(KafkaTemplate<String, String> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    /**
     * 同步段（JSON 编码、缓冲满、元数据超时）的异常向上抛，由调用方决定回退还是失败；
     * broker 侧的异步失败只记日志 —— 那时 HTTP 200 已经返回，改不了结果。
     */
    public void publish(String topic, String key, Object payload) {
        String body = writeJson(payload);
        kafkaTemplate.send(topic, key, body)
                .whenComplete((result, ex) -> {
                    // 先判 ex：失败时 result 必为 null，直接 getRecordMetadata() 就是 NPE
                    if (ex != null) {
                        log.error("[kafka] send FAILED topic={} key={} payload={}", topic, key, body, ex);
                        return;
                    }
                    if (result == null) {
                        log.error("[kafka] send returned no result topic={} key={}", topic, key);
                        return;
                    }
                    RecordMetadata meta = result.getRecordMetadata();
                    log.debug("[kafka] ok topic={} part={} off={}", topic, meta.partition(), meta.offset());
                });
    }

    //序列化为json字段
    private String writeJson(Object payload) {
        try {
            return json.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            // 本地序列化失败必须让调用方知道：吞掉等于静默丢消息
            throw new IllegalStateException("Kafka 事件序列化失败", e);
        }
    }

    /**
     * 专用 mapper，不共用 MVC 的那份：Long 同样转字符串（19 位 id 到消费端不能丢精度），
     * 时间固定 ISO-8601，且不写 __TypeId__ —— 类改名后历史消息仍可反序列化。
     */
    private static ObjectMapper buildJsonMapper() {
        SimpleModule longAsString = new SimpleModule();
        longAsString.addSerializer(Long.class, ToStringSerializer.instance);
        longAsString.addSerializer(Long.TYPE, ToStringSerializer.instance);
        return JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .addModule(longAsString)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .build();
    }
}
