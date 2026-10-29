package com.codemark.interaction.messaging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * Day31 T4：生产者封装的回调契约（不连 broker，KafkaTemplate 全是 mock）。
 */
@ExtendWith(MockitoExtension.class)
class KafkaEventPublisherTest {

    private static final String TOPIC = "codemark.danmaku";
    private static final String KEY = "700";
    private static final long MSG_ID = 1234567890123456789L;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    private KafkaEventPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new KafkaEventPublisher(kafkaTemplate);
    }

    @Test
    @DisplayName("T4-1：成功回调不抛异常；body 是自维护 JSON，19 位 id 为字符串")
    void successCallbackDoesNotThrow() {
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        when(kafkaTemplate.send(eq(TOPIC), eq(KEY), body.capture()))
                .thenReturn(CompletableFuture.completedFuture(sendResult()));

        assertThatCode(() -> publisher.publish(TOPIC, KEY, event())).doesNotThrowAnyException();

        assertThat(body.getValue())
                .as("Long 必须序列化为字符串，否则消费端解析 19 位 id 会丢精度")
                .contains("\"msgId\":\"" + MSG_ID + "\"")
                .contains("\"contentId\":\"700\"")
                .contains("\"version\":1");
    }

    @Test
    @DisplayName("T4-2：broker 侧失败只记 error 日志（含 topic/key/异常），不向调用方抛")
    void failedCallbackDoesNotThrowToCaller() {
        Logger publisherLogger = (Logger) org.slf4j.LoggerFactory.getLogger(KafkaEventPublisher.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        publisherLogger.addAppender(appender);
        try {
            when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                    .thenReturn(CompletableFuture.failedFuture(new KafkaException("broker down")));

            assertThatCode(() -> publisher.publish(TOPIC, KEY, event())).doesNotThrowAnyException();
        } finally {
            publisherLogger.detachAppender(appender);
        }

        assertThat(appender.list).anySatisfy(logged -> {
            assertThat(logged.getLevel()).isEqualTo(Level.ERROR);
            assertThat(logged.getFormattedMessage()).contains(TOPIC, KEY);
            assertThat(logged.getThrowableProxy()).isNotNull();
        });
    }

    @Test
    @DisplayName("T4-3：result 为 null 且无异常时走失败分支，不 NPE")
    void nullResultDoesNotNpe() {
        CompletableFuture<SendResult<String, String>> nullResult = new CompletableFuture<>();
        nullResult.complete(null);
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(nullResult);

        assertThatCode(() -> publisher.publish(TOPIC, KEY, event())).doesNotThrowAnyException();
    }

    private SendResult<String, String> sendResult() {
        ProducerRecord<String, String> record = new ProducerRecord<>(TOPIC, KEY, "{}");
        RecordMetadata meta = new RecordMetadata(new TopicPartition(TOPIC, 0), 0, 0, 0, 0, 0);
        return new SendResult<>(record, meta);
    }

    private DanmakuEvent event() {
        return new DanmakuEvent(MSG_ID, 700L, 7L, "前方高能",
                new BigDecimal("12.35"), "#FFFFFF", (byte) 1,
                LocalDateTime.of(2026, 10, 24, 12, 0, 0), DanmakuEvent.CURRENT_VERSION);
    }
}
