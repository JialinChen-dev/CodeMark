package com.codemark.interaction.messaging;

import com.codemark.common.messaging.KafkaJsonCodec;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Day31 唯一 Kafka 发送入口：只发不查、返回 void。
 * 调用方拿不到 Future，避免有人 .get() 把异步重新变同步。
 *
 * <p>Day32：JSON 规则收口到 {@link KafkaJsonCodec}，与消费端共用同一份 mapper。
 * 此前这里自带一份 mapper，两边一旦漂移就是「发得出去、收不回来」。</p>
 */
@Component
public class KafkaEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaEventPublisher.class);

    private final KafkaTemplate<String, String> kafkaTemplate;

    public KafkaEventPublisher(KafkaTemplate<String, String> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    /**
     * 同步段（JSON 编码、缓冲满、元数据超时）的异常向上抛，由调用方决定回退还是失败；
     * broker 侧的异步失败只记日志 —— 那时 HTTP 200 已经返回，改不了结果。
     */
    public void publish(String topic, String key, Object payload) {
        String body = KafkaJsonCodec.encode(payload);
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
}

