package com.codemark.content.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.InteractionFeignClient;
import com.codemark.common.notify.NotificationType;
import com.codemark.content.entity.Content;
import com.codemark.content.entity.ContentReviewLog;
import com.codemark.content.mapper.ContentMapper;
import com.codemark.content.mapper.ContentReviewLogMapper;
import com.codemark.content.vo.ContentReviewVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day24：内容审核 Service 单测。
 *
 * <p>Seam：{@link ContentReviewServiceImpl#review} 五个协作对象（已与用户确认）。
 * 这里<b>不碰数据库</b> —— 真库并发验证在 {@code ContentReviewConcurrencyIntegrationTest}。
 * 单测只回答一件事：<b>调用顺序对不对、边界拦没拦住。</b></p>
 *
 * <h3>为什么"顺序"要用 Mockito 的 InOrder 来钉</h3>
 * <p>契约 4.2 第 2 条「reason 的校验必须在状态变更之前」是一条<b>顺序契约</b>，
 * 不是结果契约。参数非法时抛了 4002 与否，单靠"有没有抛异常"就能验；
 * 但"有没有在抛之前就已经 update 了"必须看调用次序 ——
 * 而看次序必须是单测，因为真库里两者会一起回滚，观察不到中间态。</p>
 */
class ContentReviewServiceImplTest {

    private static final Long CONTENT_ID = 500L;
    private static final Long AUTHOR_ID = 7L;
    private static final Long ADMIN_ID = 99L;

    private ContentMapper contentMapper;
    private ContentReviewLogMapper reviewLogMapper;
    private InteractionFeignClient feignClient;
    private ContentReviewServiceImpl service;

    @BeforeEach
    void setUp() {
        contentMapper = Mockito.mock(ContentMapper.class);
        reviewLogMapper = Mockito.mock(ContentReviewLogMapper.class);
        feignClient = Mockito.mock(InteractionFeignClient.class);
        service = new ContentReviewServiceImpl(contentMapper, reviewLogMapper, feignClient);
        // Day26：审核成功后会发缓存失效事件（时机测试在 ContentReviewInvalidationTimingTest）；
        // 这里只关心审核本身的编排，事件给个 mock 即可
        org.springframework.test.util.ReflectionTestUtils.setField(service, "eventPublisher",
                Mockito.mock(org.springframework.context.ApplicationEventPublisher.class));

        when(contentMapper.updateStatus(anyLong(), any(), any())).thenReturn(1);
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(ContentStatusMachine.PENDING));
    }

    private Content content(Byte status) {
        Content c = new Content();
        c.setId(CONTENT_ID);
        c.setUserId(AUTHOR_ID);
        c.setTitle("一篇待审的图文");
        c.setStatus(status);
        return c;
    }

    // ============================================================
    @Nested
    @DisplayName("参数校验必须发生在任何写操作之前（契约 4.2 第 2 条）")
    class ValidationHappensBeforeWrites {

        @Test
        @DisplayName("下架但理由是纯空白 → 4002，且 updateStatus / 审计 / 通知一个都没调")
        void offShelfWithoutReasonWritesNothing() {
            assertThatThrownBy(() -> service.review(CONTENT_ID, ContentStatusMachine.OFF_SHELF, "   ", ADMIN_ID))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getCode())
                            .isEqualTo(ErrorCode.VALIDATION_ERROR.getCode()));

            verify(contentMapper, never()).updateStatus(anyLong(), any(), any());
            verify(reviewLogMapper, never()).insert(any());
            verify(feignClient, never()).createNotification(anyLong(), anyLong(), anyInt(), anyString(), anyLong());
        }

        @Test
        @DisplayName("status=0（改回待审）→ 被拒，且同样一个字节都没写")
        void targetStatusZeroIsRejected() {
            assertThatThrownBy(() -> service.review(CONTENT_ID, (byte) 0, "随便写点", ADMIN_ID))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getCode())
                            .isEqualTo(ErrorCode.CONTENT_STATE_NOT_ALLOWED.getCode()));

            verify(contentMapper, never()).updateStatus(anyLong(), any(), any());
            verify(reviewLogMapper, never()).insert(any());
        }

        @Test
        @DisplayName("status=null → 被拒（不是当 0 处理，也不是 NPE）")
        void nullTargetStatusIsRejected() {
            assertThatThrownBy(() -> service.review(CONTENT_ID, null, null, ADMIN_ID))
                    .isInstanceOf(BusinessException.class);

            verify(contentMapper, never()).updateStatus(anyLong(), any(), any());
        }

        @Test
        @DisplayName("显式钉住次序：校验 → 查当前 → 状态机 → update → 审计 → 通知")
        void callOrderIsPinned() {
            service.review(CONTENT_ID, ContentStatusMachine.PUBLISHED, "内容合规", ADMIN_ID);

            InOrder order = Mockito.inOrder(contentMapper, reviewLogMapper, feignClient);
            order.verify(contentMapper).selectById(CONTENT_ID);
            order.verify(contentMapper).updateStatus(CONTENT_ID, ContentStatusMachine.PENDING,
                    ContentStatusMachine.PUBLISHED);
            order.verify(reviewLogMapper).insert(any(ContentReviewLog.class));
            order.verify(feignClient).createNotification(anyLong(), anyLong(), anyInt(), anyString(), anyLong());
        }
    }

    // ============================================================
    @Nested
    @DisplayName("reason 的长度按 trim 之后算（契约 4.2 第 3 条）")
    class ReasonLengthAfterTrim {

        @Test
        @DisplayName("255 个字符 + 前后空格 → 通过，写进审计的是 trim 后的 255 字")
        void trimsBeforeLengthCheck() {
            String padded = "  " + "理".repeat(255) + "  ";

            service.review(CONTENT_ID, ContentStatusMachine.OFF_SHELF, padded, ADMIN_ID);

            ArgumentCaptor<ContentReviewLog> captor = ArgumentCaptor.forClass(ContentReviewLog.class);
            verify(reviewLogMapper).insert(captor.capture());
            assertThat(captor.getValue().getReason()).hasSize(255).doesNotStartWith(" ");
        }

        @Test
        @DisplayName("trim 后超 255 → 4002，且不写库")
        void rejectsTooLongReasonAfterTrim() {
            assertThatThrownBy(() ->
                    service.review(CONTENT_ID, ContentStatusMachine.OFF_SHELF, "理".repeat(256), ADMIN_ID))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getCode())
                            .isEqualTo(ErrorCode.VALIDATION_ERROR.getCode()));

            verify(contentMapper, never()).updateStatus(anyLong(), any(), any());
        }

        @Test
        @DisplayName("通过（status=1）时理由可空，且空理由落库为 null 而不是空串")
        void approveWithoutReasonStoresNull() {
            service.review(CONTENT_ID, ContentStatusMachine.PUBLISHED, "   ", ADMIN_ID);

            ArgumentCaptor<ContentReviewLog> captor = ArgumentCaptor.forClass(ContentReviewLog.class);
            verify(reviewLogMapper).insert(captor.capture());
            assertThat(captor.getValue().getReason()).isNull();
        }
    }

    // ============================================================
    @Nested
    @DisplayName("乐观锁：影响 0 行 = 有人抢先改过 → 409，且不写审计")
    class OptimisticLock {

        @Test
        @DisplayName("updateStatus 返回 0 → 4001 CONCURRENT_MODIFICATION，不写审计不发通知")
        void concurrentModificationAbortsBeforeAudit() {
            when(contentMapper.updateStatus(anyLong(), any(), any())).thenReturn(0);

            assertThatThrownBy(() -> service.review(CONTENT_ID, ContentStatusMachine.PUBLISHED, null, ADMIN_ID))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getCode())
                            .isEqualTo(ErrorCode.CONCURRENT_MODIFICATION.getCode()));

            verify(reviewLogMapper, never()).insert(any());
            verify(feignClient, never()).createNotification(anyLong(), anyLong(), anyInt(), anyString(), anyLong());
        }

        @Test
        @DisplayName("updateStatus 带的是「我读到的」状态，不是无条件覆盖")
        void updateCarriesTheStatusItRead() {
            when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(ContentStatusMachine.OFF_SHELF));

            service.review(CONTENT_ID, ContentStatusMachine.PUBLISHED, "误判，恢复", ADMIN_ID);

            verify(contentMapper).updateStatus(CONTENT_ID, ContentStatusMachine.OFF_SHELF,
                    ContentStatusMachine.PUBLISHED);
        }
    }

    // ============================================================
    @Nested
    @DisplayName("审计行内容：四个字段缺一不可")
    class AuditRow {

        @Test
        @DisplayName("记录 from / to / reason / operatorId / contentId")
        void recordsAllFiveFields() {
            service.review(CONTENT_ID, ContentStatusMachine.OFF_SHELF, " 含 广告 ", ADMIN_ID);

            ArgumentCaptor<ContentReviewLog> captor = ArgumentCaptor.forClass(ContentReviewLog.class);
            verify(reviewLogMapper).insert(captor.capture());
            ContentReviewLog log = captor.getValue();
            assertThat(log.getContentId()).isEqualTo(CONTENT_ID);
            assertThat(log.getFromStatus()).isEqualTo(ContentStatusMachine.PENDING);
            assertThat(log.getToStatus()).isEqualTo(ContentStatusMachine.OFF_SHELF);
            assertThat(log.getReason()).isEqualTo("含 广告");
            assertThat(log.getOperatorId()).isEqualTo(ADMIN_ID);
        }

        @Test
        @DisplayName("审核必须幂等：对已下架内容再次「通过」→ 成功，审计记 2 → 1")
        void approveAlreadyOffShelvedContentSucceeds() {
            when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(ContentStatusMachine.OFF_SHELF));

            service.review(CONTENT_ID, ContentStatusMachine.PUBLISHED, "误判，恢复", ADMIN_ID);

            ArgumentCaptor<ContentReviewLog> captor = ArgumentCaptor.forClass(ContentReviewLog.class);
            verify(reviewLogMapper).insert(captor.capture());
            assertThat(captor.getValue().getFromStatus()).isEqualTo(ContentStatusMachine.OFF_SHELF);
        }
    }

    // ============================================================
    @Nested
    @DisplayName("跨库通知：actor 必须是管理员，且失败绝不能回滚审核")
    class CrossServiceNotification {

        @Test
        @DisplayName("⚠️ actorId 传的是操作人（管理员），不是作者自己")
        void actorIsTheOperatorNotTheAuthor() {
            service.review(CONTENT_ID, ContentStatusMachine.PUBLISHED, null, ADMIN_ID);

            // receiver = 作者，actor = 管理员。
            // 若 actor 也传作者，interaction-service 会走「自己操作自己不通知」直接 return，
            // 审核通知被静默丢弃，作者永远不知道自己过了还是被驳回。
            verify(feignClient).createNotification(
                    eq(AUTHOR_ID), eq(CONTENT_ID), eq(NotificationType.REVIEW), anyString(), eq(ADMIN_ID));
        }

        @Test
        @DisplayName("通知文案带上具体理由（作者有权知道为什么被驳回）")
        void notificationTextCarriesTheReason() {
            service.review(CONTENT_ID, ContentStatusMachine.OFF_SHELF, "涉嫌抄袭", ADMIN_ID);

            ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
            verify(feignClient).createNotification(eq(AUTHOR_ID), eq(CONTENT_ID), eq(NotificationType.REVIEW),
                    text.capture(), eq(ADMIN_ID));
            assertThat(text.getValue())
                    .contains("涉嫌抄袭")
                    .contains("一篇待审的图文");
        }

        @Test
        @DisplayName("⚠️ 通知失败（Feign 挂）→ 审核照样成功，不抛异常")
        void notificationFailureDoesNotRollBackReview() {
            doThrow(new RuntimeException("connection refused"))
                    .when(feignClient).createNotification(anyLong(), anyLong(), anyInt(), anyString(), anyLong());

            ContentReviewVO result = service.review(CONTENT_ID, ContentStatusMachine.PUBLISHED, null, ADMIN_ID);

            assertThat(result.getStatus()).isEqualTo(ContentStatusMachine.PUBLISHED);
            verify(reviewLogMapper).insert(any(ContentReviewLog.class));
        }

        /**
         * 🔴 Review 抓到的真 P0：审核通知原先复用 type=1/2，
         * 而契约里 1=点赞、2=评论、3=系统，**没有审核**。
         * 于是作者在通知中心看到的是一条挂着"点赞"标签的下架通知，
         * 按类型筛选时审核通知会混进点赞/评论列表。
         *
         * <p>更糟的是它污染去重键：type 变成承载两种语义的槽位，
         * "同一条内容被同一管理员审两次但结果不同"只能靠 related_id 侥幸区分。</p>
         */
        @Test
        @DisplayName("🔴 审核通知的 type 必须是 4，不能复用 1（点赞）/ 2（评论）")
        void reviewNotificationUsesItsOwnType() {
            service.review(CONTENT_ID, ContentStatusMachine.PUBLISHED, null, ADMIN_ID);

            ArgumentCaptor<Integer> type = ArgumentCaptor.forClass(Integer.class);
            verify(feignClient).createNotification(eq(AUTHOR_ID), eq(CONTENT_ID), type.capture(),
                    anyString(), eq(ADMIN_ID));

            assertThat(type.getValue())
                    .as("1=点赞、2=评论 是别人的语义。复用会让作者看到挂着「点赞」标签的下架通知")
                    .isNotIn(NotificationType.LIKE, NotificationType.COMMENT);
            assertThat(type.getValue()).isEqualTo(NotificationType.REVIEW);
        }

        @ParameterizedTest(name = "内容无作者（userId=null）时 type={0} 也不炸")
        @ValueSource(ints = {1, 2})
        @DisplayName("userId=null 的脏数据 → 跳过通知，不 NPE")
        void nullAuthorSkipsNotification(int type) {
            Content orphan = content(ContentStatusMachine.PENDING);
            orphan.setUserId(null);
            when(contentMapper.selectById(CONTENT_ID)).thenReturn(orphan);

            assertThat(service.review(CONTENT_ID, (byte) type, "理由", ADMIN_ID).getStatus())
                    .isEqualTo((byte) type);
            verify(feignClient, never()).createNotification(anyLong(), anyLong(), anyInt(), anyString(), anyLong());
        }
    }

    // ============================================================
    @Nested
    @DisplayName("🔴 返回值不能是「只填了两个字段的假 Content 实体」（review P1）")
    class ReturnValueHonesty {

        /**
         * 🔴 初版 {@code review} 返回 {@code Content}，做法是 new 一个空实体
         * 然后只 set id 和 status，其余 11 个字段全是 null。
         *
         * <p>问题不在于「浪费了一个对象」，而在于<b>它是一个谎</b>：
         * 返回类型告诉调用方「这是一条完整的内容」，实际上它不是。
         * 后果有三个，且都是静默的：</p>
         *
         * <ol>
         *   <li>任何人后来写 {@code result.getTitle()} 拿到 null，<b>编译通过、运行不报错</b>，
         *       界面上标题变空；</li>
         *   <li>如果哪天有人图省事改成「直接返回 selectById 读到的那个 current」，
         *       响应里会突然多出 contentText / viewCount / likeCount ——
         *       契约只允许两个字段，属于契约泄露，而且不会有任何测试红；</li>
         *   <li>实体上任何带 {@code FieldFill} 的字段将来被别处 fill 过之后，
         *       响应里会多出随机值。</li>
         * </ol>
         *
         * <p>修法是让类型本身只装得下契约允许的东西：
         * 返回 {@code ContentReviewVO}（只有 id + status），
         * 想要第三个字段编译器就会拦你。</p>
         */
        @Test
        @DisplayName("返回值类型是 ContentReviewVO，不是 Content 实体")
        void returnsDedicatedVoNotHalfFilledEntity() {
            Object result = service.review(CONTENT_ID, ContentStatusMachine.PUBLISHED, null, ADMIN_ID);

            assertThat(result)
                    .as("返回 Content 实体 = 对外承诺了一个「完整内容」，实际只有 2/13 字段有值")
                    .isNotInstanceOf(Content.class);
            assertThat(result).isInstanceOf(ContentReviewVO.class);
        }

        /**
         * 反面对照证词：VO 上<b>只有</b>契约要的那两个字段。
         *
         * <p>没有这条，上面那条只验了「不是 Content」，
         * 将来有人往 VO 上加 viewCount 时没人会拦 ——
         * 而那正是这个类型存在的唯一目的（把出参钉死在契约上）。</p>
         */
        @Test
        @DisplayName("ContentReviewVO 上只有 id 和 status 两个字段")
        void voCarriesNothingButTheContract() {
            var declared = Arrays.stream(ContentReviewVO.class.getDeclaredFields())
                    .map(Field::getName)
                    .toList();

            assertThat(declared)
                    .as("VO 存在的意义就是「出参钉死在契约上」。多一个字段就多一份泄露的可能")
                    .containsExactlyInAnyOrder("id", "status");
        }
    }

    // ============================================================
    @Nested
    @DisplayName("内容不存在")
    class ContentMissing {

        @Test
        @DisplayName("selectById 返回 null → 2001，且不写库不通知")
        void missingContentThrowsNotFound() {
            when(contentMapper.selectById(CONTENT_ID)).thenReturn(null);

            assertThatThrownBy(() -> service.review(CONTENT_ID, ContentStatusMachine.PUBLISHED, null, ADMIN_ID))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getCode())
                            .isEqualTo(ErrorCode.CONTENT_NOT_FOUND.getCode()));

            verify(contentMapper, never()).updateStatus(anyLong(), any(), any());
            verify(feignClient, never()).createNotification(anyLong(), anyLong(), anyInt(), anyString(), anyLong());
        }
    }
}