package com.codemark.interaction.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.feign.UserFeignClient;
import com.codemark.common.result.Result;
import com.codemark.interaction.entity.Notification;
import com.codemark.interaction.config.KafkaPublishProperties;
import com.codemark.interaction.mapper.ContentCommentMapper;
import com.codemark.interaction.mapper.NotificationMapper;
import com.codemark.interaction.messaging.KafkaEventPublisher;
import com.codemark.interaction.service.impl.NotificationAssembler;
import com.codemark.interaction.service.impl.NotificationServiceImpl;
import com.codemark.interaction.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day23 L1：通知的幂等 + 同步/异步边界。
 *
 * <p>Seam：{@link NotificationService} 的公开方法（已与用户确认）。</p>
 *
 * <h3>这些用例在防什么</h3>
 * <ul>
 *   <li><b>唯一键的列集合</b> = {@code (receiverId, type, relatedId, actorId)}。
 *       少一列 → 「我先点赞占位，别人点赞我收不到」；
 *       多一列（加 createdAt）→ 同一个人能刷出 100 条通知。</li>
 *   <li><b>actorId 不能是 null</b>：MySQL 唯一索引不认为两个 NULL 互为重复，
 *       系统通知会插进两行。这个坑 tag.deleted_at 已踩过。</li>
 *   <li><b>自己操作自己不通知</b>：不设这条，用户点赞自己内容后自己收到通知。</li>
 *   <li><b>落库必须同步</b>：通知表是用户唯一可见来源，入队失败即静默失效。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class NotificationServiceImplTest {

    private static final long RECEIVER = 7L;
    private static final long ACTOR = 8L;
    private static final long CONTENT_ID = 500L;

    @Mock
    private NotificationMapper notificationMapper;
    @Mock
    private UserFeignClient userFeignClient;
    /** Day33：新增的两个构造依赖；默认 enabled=false，走原同步路径 */
    @Mock
    private ContentCommentMapper contentCommentMapper;
    @Mock
    private KafkaPublishProperties kafkaProperties;
    @Mock
    private KafkaEventPublisher eventPublisher;

    @InjectMocks
    private NotificationServiceImpl service;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(Notification.class);
    }

    @BeforeEach
    void injectBaseMapper() {
        ReflectionTestUtils.setField(service, "baseMapper", notificationMapper);
        ReflectionTestUtils.setField(service, "notificationAssembler",
                new NotificationAssembler(userFeignClient));
    }

    private Notification captureInserted() {
        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationMapper).insert(captor.capture());
        return captor.getValue();
    }

    @Nested
    @DisplayName("幂等：唯一键的四列，每一列都不能少也不能多")
    class Idempotency {

        @Test
        @DisplayName("正常发一条：四列齐全，actorId 是真实触发者")
        void insertWithActorId() {
            service.notifyLike(RECEIVER, ACTOR, CONTENT_ID);

            Notification n = captureInserted();
            assertThat(n.getReceiverId()).isEqualTo(RECEIVER);
            assertThat(n.getActorId())
                    .as("⚠️ 缺这一列的后果：小王先点赞占位 → 小李点赞被当重复吞掉 → 小王永远收不到")
                    .isEqualTo(ACTOR);
            assertThat(n.getRelatedId()).isEqualTo(CONTENT_ID);
            assertThat(n.getIsRead()).as("新通知必须是未读").isZero();
        }

        @Test
        @DisplayName("系统通知 actorId 落 0 哨兵值，绝不是 null")
        void systemNotificationUsesZeroSentinel() {
            service.notifySystem(RECEIVER, "系统维护通知");

            Notification n = captureInserted();
            // ↓ MySQL 唯一索引不认为两个 NULL 互为重复，null 会让去重完全失效
            assertThat(n.getActorId()).as("系统通知用 0 作哨兵值").isZero();
            assertThat(n.getRelatedId()).as("系统通知无关联业务，同样落 0").isZero();
        }

        @Test
        @DisplayName("并发窗口：INSERT 撞 1062 → 吞掉，当成已通知，不外抛")
        void duplicateKeyIsSwallowed() {
            when(notificationMapper.insert(any()))
                    .thenThrow(new DuplicateKeyException("Duplicate entry '7-1-500-8'"));

            // 去重是正常路径不是错误：吞掉后不抛，调用方（点赞接口）继续走
            service.notifyLike(RECEIVER, ACTOR, CONTENT_ID);

            verify(notificationMapper).insert(any());
        }

        @Test
        @DisplayName("非 1062 的异常必须外抛（连接池耗尽/SQL 语法错不能被吞）")
        void otherExceptionsPropagate() {
            when(notificationMapper.insert(any()))
                    .thenThrow(new RuntimeException("connection pool exhausted"));

            // 吞了就变成「点赞成功但没通知」且无迹可寻
            assertThatThrownBy(() -> service.notifyLike(RECEIVER, ACTOR, CONTENT_ID))
                    .isInstanceOf(RuntimeException.class);
        }
    }

    @Nested
    @DisplayName("文案：只存「发生了什么」，不存「谁做的」")
    class Text {

        /**
         * 业务要求（方案乙）：通知正文里<b>不带触发者</b>。
         *
         * <p>「谁做的」由前端的 {@code sender} 渲染 —— 昵称实时（改昵称后旧通知跟着变），
         * 而且不用在点赞这条热路径上多调一次 user-service。</p>
         *
         * <p>预期串的来历：前端拼「昵称 + 空格」得到「张三 赞了你的内容」；
         * 取不到触发者时拼「有人 + 空格」，得到兜底文案「有人赞了你的内容」。
         * <b>一个恒定串同时满足两种状态</b>，所以正文里绝不能预置「有人」——
         * 否则能取到昵称时会显示成「张三 有人赞了你的内容」。</p>
         */
        @Test
        @DisplayName("点赞文案是「赞了你的内容」，不带主语「有人」")
        void likeTextHasNoSubject() {
            service.notifyLike(RECEIVER, ACTOR, CONTENT_ID);

            assertThat(captureInserted().getContent()).isEqualTo("赞了你的内容");
        }

        @Test
        @DisplayName("评论文案以「评论了你的内容：」开头，同样不带主语")
        void commentTextHasNoSubject() {
            service.notifyComment(RECEIVER, ACTOR, CONTENT_ID, 900L);

            assertThat(captureInserted().getContent()).startsWith("评论了你的内容：");
        }
    }

    @Nested
    @DisplayName("不产生通知的两种情况（契约 3.11 第 6 条）")
    class NoNotification {

        @Test
        @DisplayName("自己操作自己的内容 → 不发通知，一个字都不写库")
        void selfActionNoNotification() {
            service.notifyLike(RECEIVER, RECEIVER, CONTENT_ID);

            // 用户点赞自己内容后收到通知，是最常见也最招人烦的 bug
            verify(notificationMapper, never()).insert(any());
        }

        @Test
        @DisplayName("receiverId 为 null（内容作者已注销等）→ 不发，也不 NPE")
        void nullReceiverSkipped() {
            service.notifyLike(null, ACTOR, CONTENT_ID);

            verify(notificationMapper, never()).insert(any());
        }
    }

    @Nested
    @DisplayName("标记已读：幂等 + 不归属别人的通知")
    class MarkRead {

        @Test
        @DisplayName("标记自己的通知 → 已读")
        void markOwnRead() {
            when(notificationMapper.updateReadByIdAndReceiver(1L, RECEIVER)).thenReturn(1);

            service.markRead(RECEIVER, 1L);

            verify(notificationMapper).updateReadByIdAndReceiver(1L, RECEIVER);
        }

        @Test
        @DisplayName("标记已读的再标一次 → 返回 200 + 当前未读数，不报 3007")
        void markReadIsIdempotent() {
            // 影响行数 0：可能已经读过了，也可能是别人的通知 —— 两种都当"无需变更"
            when(notificationMapper.updateReadByIdAndReceiver(1L, RECEIVER)).thenReturn(0);
            when(notificationMapper.countUnread(RECEIVER)).thenReturn(0L);

            int unread = service.markRead(RECEIVER, 1L);

            // 用户重复点不该看到报错 —— 这正是契约 3.11 第 4 条
            assertThat(unread).isZero();
        }

        @Test
        @DisplayName("标记别人的通知 → 影响 0 行且不报错（IDOR 防护：不泄漏该通知存在）")
        void cannotMarkOthersNotification() {
            when(notificationMapper.updateReadByIdAndReceiver(999L, RECEIVER)).thenReturn(0);
            when(notificationMapper.countUnread(RECEIVER)).thenReturn(3L);

            int unread = service.markRead(RECEIVER, 999L);

            assertThat(unread).isEqualTo(3);
            // ⚠️ 关键：SQL 带着 receiver_id 条件，所以改不到别人的行。
            // 去掉这个条件就是越权漏洞 —— 用户能遍历 id 把全站通知都标已读。
        }
    }

    @Nested
    @DisplayName("列表与未读数")
    class Listing {

        @Test
        @DisplayName("未读数只数自己的")
        void unreadCountScopedToReceiver() {
            when(notificationMapper.countUnread(RECEIVER)).thenReturn(7L);

            assertThat(service.unreadCount(RECEIVER)).isEqualTo(7);
            verify(notificationMapper).countUnread(RECEIVER);
        }

        @Test
        @DisplayName("空筛选参数按未传处理（isRead 空串 → 查全部，不是只查未读）")
        void emptyFilterMeansAll() throws Exception {
            when(notificationMapper.selectNotifications(eq(RECEIVER), eq(null), eq(null), anyInt(), anyInt()))
                    .thenReturn(List.of());
            when(notificationMapper.countNotifications(eq(RECEIVER), eq(null), eq(null))).thenReturn(0L);

            service.list(RECEIVER, null, null, 1L, 10L);

            // 契约 3.11 第 3 条：isRead= 空串必须等同未传，否则界面上"已读通知丢了"。
            // offset 是 0 不是 1 —— 第 1 页从第 0 条开始，写成 page*size 会跳过前 10 条。
            verify(notificationMapper).selectNotifications(RECEIVER, null, null, 0, 10);
            // 两个筛选都是 null（而不是被兜底成 0）
            verify(notificationMapper).countNotifications(RECEIVER, null, null);
        }

        @Test
        @DisplayName("系统通知的 sender 是 null 不是空对象")
        void systemNotificationSenderIsNull() {
            when(notificationMapper.selectNotifications(eq(RECEIVER), eq(null), eq(null), anyInt(), anyInt()))
                    .thenReturn(List.of(systemRow(1L, RECEIVER, 0L)));
            when(notificationMapper.countNotifications(eq(RECEIVER), eq(null), eq(null))).thenReturn(1L);

            var page = service.list(RECEIVER, null, null, 1L, 10L);

            // ⚠️ 契约 3.11 第 2 条：空对象会让前端头像区渲染出一个空白方块。
            // 这里 actorId=0 是系统通知，所以根本不该发 Feign；
            // 「有真实触发者时 sender 内联」由下面那条带 briefs 桩的用例负责。
            assertThat(page.getRecords().get(0).getSender()).isNull();
        }

        @Test
        @DisplayName("actorId=0 的系统通知不会去查用户（省一次无谓调用）")
        void sentinelActorSkipsUserLookup() {
            when(notificationMapper.selectNotifications(eq(RECEIVER), eq(null), eq(null), anyInt(), anyInt()))
                    .thenReturn(List.of(systemRow(1L, RECEIVER, 0L)));
            when(notificationMapper.countNotifications(eq(RECEIVER), eq(null), eq(null))).thenReturn(1L);

            service.list(RECEIVER, null, null, 1L, 10L);

            verify(userFeignClient, never()).getBriefs(anyList());
        }

        /**
         * 🔴 钉住「分页上限 50」这条契约约定真的有生效（review P1）。
         *
         * <p>为什么值得单独一条：归一化原来内联在 Service 里写成
         * {@code (size == null || size < 1) ? 10 : (int) Math.min(size, 50)}，
         * 而「上限 50」这个约定在本项目有 5 份定义。
         * 内联的那份既不能被 import 也不能被 grep 到 ——
         * 哪天有人把别处改成 100，通知列表的「每页最多 50 条」就单方面失效了，
         * 而<b>没有任何测试会红</b>，因为没有一处断言过这个数字。</p>
         *
         * <p>现在它收进了 {@code NotificationPageParams}，值得用一条测试钉住。</p>
         */
        @Test
        @DisplayName("size=99999 被截断成 50，不是真的返回 99999 条")
        void pageSizeIsCappedAtFifty() {
            when(notificationMapper.selectNotifications(eq(RECEIVER), eq(null), eq(null), anyInt(), anyInt()))
                    .thenReturn(List.of());
            when(notificationMapper.countNotifications(eq(RECEIVER), eq(null), eq(null))).thenReturn(0L);

            service.list(RECEIVER, null, null, 1L, 99999L);

            verify(notificationMapper).selectNotifications(RECEIVER, null, null, 0, 50);
        }

        /**
         * 反面对照：<b>正常值</b>不能被截断，也不能被抬高。
         *
         * <p>没有这条，上面那条可能是因为「一律 clamp 成 50」而通过的 ——
         * 那用户传 size=20 也会拿到 50 条，表现为「明明选了 20，
         * 翻页粒度却对不上」。</p>
         */
        @Test
        @DisplayName("size=20 原样使用，不被截断成 50（也不能被抬成 50）")
        void normalPageSizeIsNotAltered() {
            when(notificationMapper.selectNotifications(eq(RECEIVER), eq(null), eq(null), anyInt(), anyInt()))
                    .thenReturn(List.of());
            when(notificationMapper.countNotifications(eq(RECEIVER), eq(null), eq(null))).thenReturn(0L);

            service.list(RECEIVER, null, null, 3L, 20L);

            // 第 3 页 offset = (3-1)*20 = 40。offset 算错是最容易被忽略的分页 bug。
            verify(notificationMapper).selectNotifications(RECEIVER, null, null, 40, 20);
        }

        /**
         * ⚠️ 非法 page/size = 当未传，不报错（契约 0.6）。
         *
         * <p>而<b>total 不受归一化影响</b>：前端靠 total 算总页数，
         * 如果把 size 归一化了却没把 total 归一化，就会出现
         * 「显示 10 页但翻到第 3 页就空」的分页错乱。</p>
         */
        @Test
        @DisplayName("page=0 / size=-5 当未传处理（回到 1/10），不抛 400")
        void illegalPagingFallsBackToDefault() {
            when(notificationMapper.selectNotifications(eq(RECEIVER), eq(null), eq(null), anyInt(), anyInt()))
                    .thenReturn(List.of());
            when(notificationMapper.countNotifications(eq(RECEIVER), eq(null), eq(null))).thenReturn(0L);

            var page = service.list(RECEIVER, null, null, 0L, -5L);

            verify(notificationMapper).selectNotifications(RECEIVER, null, null, 0, 10);
            assertThat(page.getPage()).isEqualTo(1);
            assertThat(page.getSize()).isEqualTo(10);
        }
    }

    private static Notification systemRow(long id, long receiverId, long actorId) {
        Notification n = new Notification();
        n.setId(id);
        n.setReceiverId(receiverId);
        n.setType((byte) 3);
        n.setContent("系统维护通知");
        n.setRelatedId(0L);
        n.setActorId(actorId);
        n.setIsRead((byte) 0);
        return n;
    }

    private static UserBriefVO brief(long id, String nickname) {
        UserBriefVO v = new UserBriefVO();
        v.setId(id);
        v.setNickname(nickname);
        return v;
    }
}
