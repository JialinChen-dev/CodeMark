package com.codemark.interaction.notification;

import com.codemark.common.feign.UserFeignClient;
import com.codemark.interaction.config.KafkaPublishProperties;
import com.codemark.interaction.entity.ContentComment;
import com.codemark.interaction.mapper.ContentCommentMapper;
import com.codemark.interaction.mapper.NotificationMapper;
import com.codemark.interaction.messaging.KafkaEventPublisher;
import com.codemark.interaction.service.impl.NotificationAssembler;
import com.codemark.interaction.service.impl.NotificationServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Day33 通道 B：通知生产双分支（红测试）。
 *
 * <p>Seam：{@link NotificationService} 的公开方法。开关关闭时必须与今天完全一致
 * （同步插入）；打开时只发布事件、不落库。<b>发布失败回退同步写</b>是本通道唯一允许的回退，
 * 因为通知写被 5 列唯一索引保护、重复无害；这条与点赞计数「绝不回退」正好相反。</p>
 *
 * <p>Oracle：§2 B17–B22 / §3.2 E17–E28。断言看的是「有没有写库」「发布了什么」，
 * 不看内部是 dispatch 还是 if-else。</p>
 */
@ExtendWith(MockitoExtension.class)
class NotificationAsyncRedTest {

    private static final long RECEIVER = 7L;
    private static final long ACTOR = 8L;
    private static final long CONTENT_ID = 500L;
    private static final long COMMENT_ID = 900L;
    private static final String TOPIC = "codemark.notification";

    @Mock
    private NotificationMapper notificationMapper;
    @Mock
    private UserFeignClient userFeignClient;
    @Mock
    private NotificationAssembler notificationAssembler;
    @Mock
    private ContentCommentMapper contentCommentMapper;
    @Mock
    private KafkaPublishProperties kafkaProperties;
    @Mock
    private KafkaEventPublisher eventPublisher;

    @InjectMocks
    private NotificationServiceImpl service;

    @BeforeEach
    void injectBaseMapper() {
        ReflectionTestUtils.setField(service, "baseMapper", notificationMapper);
    }

    @Test
    @DisplayName("C9-1：开关关闭 → 仍同步插入，一条消息都不发")
    void disabledKeepsSynchronousInsert() {
        lenient().when(kafkaProperties.isEnabled()).thenReturn(false);

        service.notifyLike(RECEIVER, ACTOR, CONTENT_ID);

        verify(notificationMapper).insert(any());
        verify(eventPublisher, never()).publish(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("C9-2：开关打开 → 不写库，只发一条事件（key=receiverId）")
    void enabledPublishesInsteadOfInserting() throws Exception {
        lenient().when(kafkaProperties.isEnabled()).thenReturn(true);

        service.notifyLike(RECEIVER, ACTOR, CONTENT_ID);

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publish(anyString(), anyString(), payload.capture());
        verify(notificationMapper, never()).insert(any());

        assertThat(lastTopic()).isEqualTo(TOPIC);
        assertThat(lastKey()).isEqualTo(String.valueOf(RECEIVER));
        Object event = payload.getValue();
        assertThat(event.getClass().getSimpleName())
                .as("事件必须是 NotificationEvent，不能复用 LikeEvent（评论通知没有点赞事件）")
                .isEqualTo("NotificationEvent");
        assertThat(read(event, "receiverId")).isEqualTo(RECEIVER);
        assertThat(read(event, "actorId")).isEqualTo(ACTOR);
        assertThat(read(event, "type")).isEqualTo(1);
        assertThat(read(event, "relatedId")).isEqualTo(CONTENT_ID);
        assertThat(read(event, "bizSubId")).isEqualTo(0L);
        assertThat(read(event, "content")).isEqualTo("赞了你的内容");
    }

    @Test
    @DisplayName("C9-3：评论文案在发布时定稿（含摘要），消费端不再查评论表")
    void commentContentIsFinalizedAtPublishTime() {
        lenient().when(kafkaProperties.isEnabled()).thenReturn(true);
        lenient().when(contentCommentMapper.selectById(COMMENT_ID)).thenReturn(comment("正文"));

        service.notifyComment(RECEIVER, ACTOR, CONTENT_ID, COMMENT_ID);

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publish(anyString(), anyString(), payload.capture());

        Object event = payload.getValue();
        assertThat(read(event, "bizSubId"))
                .as("bizSubId 是 commentId，relatedId 是 contentId")
                .isEqualTo(COMMENT_ID);
        assertThat(String.valueOf(read(event, "content")))
                .startsWith("评论了你的内容：")
                .contains("正文");
    }

    @Test
    @DisplayName("C9-4：自己操作自己 → 零发布、零写库")
    void selfActionProducesNothing() {
        lenient().when(kafkaProperties.isEnabled()).thenReturn(true);

        service.notifyLike(RECEIVER, RECEIVER, CONTENT_ID);

        verify(eventPublisher, never()).publish(anyString(), anyString(), any());
        verify(notificationMapper, never()).insert(any());
    }

    @Test
    @DisplayName("C9-5：receiverId 为空 → 不发事件、不写库、不 NPE")
    void nullReceiverProducesNothing() {
        lenient().when(kafkaProperties.isEnabled()).thenReturn(true);

        assertThatCode(() -> service.notifyLike(null, ACTOR, CONTENT_ID))
                .doesNotThrowAnyException();

        verify(eventPublisher, never()).publish(anyString(), anyString(), any());
        verify(notificationMapper, never()).insert(any());
    }

    @Test
    @DisplayName("C9-6：发布同步段失败 → 回退同步写一条，调用方不抛")
    void publishFailureFallsBackToSyncWrite() {
        lenient().when(kafkaProperties.isEnabled()).thenReturn(true);
        lenient().doThrow(new IllegalStateException("broker down"))
                .when(eventPublisher).publish(anyString(), anyString(), any());

        assertThatCode(() -> service.notifyLike(RECEIVER, ACTOR, CONTENT_ID))
                .as("通知是旁路：broker 抖动不能让点赞失败；回退写库是安全的（唯一索引幂等）")
                .doesNotThrowAnyException();

        verify(notificationMapper).insert(any());
    }

    @Test
    @DisplayName("C9-7：审核通知（type=4）保持同步，开关打开也不发事件")
    void auditNotificationStaysSynchronous() throws Exception {
        lenient().when(kafkaProperties.isEnabled()).thenReturn(true);

        Method notify = NotificationServiceImpl.class.getMethod("notify",
                Long.class, Long.class, Integer.class, Long.class, String.class);
        notify.invoke(service, RECEIVER, ACTOR, 4, CONTENT_ID, "审核通过");

        verify(notificationMapper).insert(any());
        verify(eventPublisher, never()).publish(anyString(), anyString(), any());
    }

    // ------------------------------------------------------------------

    private String lastTopic() throws Exception {
        return captured("topic");
    }

    private String lastKey() throws Exception {
        return captured("key");
    }

    private String captured(String property) throws Exception {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(eventPublisher).publish(captor.capture(), captor.capture(), any());
        return property.equals("topic") ? captor.getAllValues().get(0)
                : captor.getAllValues().get(1);
    }

    private static Object read(Object event, String accessor) {
        try {
            Method method = event.getClass().getMethod(accessor);
            method.setAccessible(true);
            return method.invoke(event);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("NotificationEvent 缺少访问器 " + accessor + "()", e);
        }
    }

    private static ContentComment comment(String text) {
        ContentComment row = new ContentComment();
        row.setId(COMMENT_ID);
        row.setContent(text);
        return row;
    }
}
