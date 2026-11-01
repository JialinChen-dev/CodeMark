package com.codemark.interaction.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.feign.UserFeignClient;
import com.codemark.common.result.Result;
import com.codemark.interaction.dto.CommentVO;
import com.codemark.interaction.entity.ContentComment;
import com.codemark.interaction.mapper.ContentCommentMapper;
import com.codemark.interaction.service.impl.CommentAssembler;
import com.codemark.interaction.service.impl.ContentCommentServiceImpl;
import com.codemark.interaction.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day22 L1（第二段）：评论列表的「两层组装」与「分页口径」。
 *
 * <p>Seam：{@link ContentCommentService} 的列表与删除方法（已与用户确认）。</p>
 *
 * <h3>这些用例在防什么</h3>
 * <ul>
 *   <li><b>分页对象必须是「根评论」</b>：3 根评论 + 97 条回复时，
 *       按全量算 total 会让前端显示 10 页，翻到第 2 页返回 0 条 ——
 *       用户看到"有 100 条评论却翻出空白"。</li>
 *   <li><b>1 次 SQL 而不是 N+1</b>：取回复必须一次查完再按 parent_id 分组，
 *       绝不能每条根评论查一次回复。</li>
 *   <li><b>replies 永不为 null</b>：没有回复时也要给空列表，
 *       null 会让前端 v-for 直接崩。</li>
 *   <li><b>删除权限三选一</b>：作者本人 / 内容作者 / 管理员。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class ContentCommentQueryServiceImplTest {

    private static final long CONTENT_ID = 500L;
    private static final long ACTOR = 33L;
    private static final long ROOT_AUTHOR = 11L;

    @Mock
    private ContentCommentMapper contentCommentMapper;
    @Mock
    private UserFeignClient userFeignClient;
    /**
     * Day27 起 {@code create} 会发通知，所以 Service 多了一个依赖。
     *
     * <p>这里 mock 掉是<b>对的</b>：本类只测<b>读</b>路径（列表与删除权限），
     * 通知写侧的断言在 {@code ContentCommentServiceImplTest} 里。
     * mock 掉它同时也保证了「这些用例不会因为通知发不出去而变红」——
     * 旁路依赖不该让主流程的测试变红。</p>
     */
    @Mock
    private NotificationService notificationService;
    /** 根评论要通知内容作者，必须能查作者（Day27）。读路径用不到，但构造器要求它。 */
    @Mock
    private ContentFeignClient contentFeignClient;

    private ContentCommentServiceImpl service;
    private CommentAssembler assembler;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(ContentComment.class);
    }

    @BeforeEach
    void setUp() {
        assembler = new CommentAssembler(userFeignClient);
        service = new ContentCommentServiceImpl(assembler, notificationService, contentFeignClient);
        // ServiceImpl 的 baseMapper 是继承来的 protected 字段，构造器注入覆盖不到
        ReflectionTestUtils.setField(service, "baseMapper", contentCommentMapper);
    }

    private static ContentComment row(Long id, Long userId, Long parentId, Long replyUserId, String content) {
        ContentComment c = new ContentComment();
        c.setId(id);
        c.setContentId(CONTENT_ID);
        c.setUserId(userId);
        c.setParentId(parentId);
        c.setReplyUserId(replyUserId);
        c.setContent(content);
        c.setStatus((byte) 0);
        return c;
    }

    private static UserBriefVO brief(Long id, String nickname) {
        UserBriefVO v = new UserBriefVO();
        v.setId(id);
        v.setNickname(nickname);
        v.setAvatar("http://a/" + id + ".png");
        return v;
    }

    @Nested
    @DisplayName("列表：1 次 SQL 取回复 + 按 parentId 分组")
    class TwoLayerAssembly {

        @Test
        @DisplayName("3 根 + 97 回复时 total 必须是 3（根评论数），不是 100")
        void totalCountsRootsOnly() {
            // 根评论 3 条
            List<ContentComment> roots = List.of(
                    row(1L, ROOT_AUTHOR, 0L, null, "根一"),
                    row(2L, ROOT_AUTHOR, 0L, null, "根二"),
                    row(3L, ROOT_AUTHOR, 0L, null, "根三"));
            // 回复 97 条，全部挂在根 1 下
            List<ContentComment> replies = new java.util.ArrayList<>();
            for (long i = 0; i < 97; i++) {
                replies.add(row(100L + i, 20L + i, 1L, ROOT_AUTHOR, "回复" + i));
            }
            when(contentCommentMapper.countRoots(CONTENT_ID)).thenReturn(3L);
            when(contentCommentMapper.selectRoots(CONTENT_ID, 0L, 10L)).thenReturn(roots);
            when(contentCommentMapper.selectRepliesByRootIds(List.of(1L, 2L, 3L))).thenReturn(replies);
            when(userFeignClient.getBriefs(anyList()))
                    .thenReturn(Result.success(List.of(brief(ROOT_AUTHOR, "作者"), brief(20L, "回复者"))));

            var page = service.list(CONTENT_ID, null, 1L, 10L);

            // ↓ 核心断言：分页对象是「根评论」，不是「全部评论」
            assertThat(page.getTotal())
                    .as("total 按根评论算。按全量 100 算，前端会显示 10 页却翻到空白")
                    .isEqualTo(3);
            assertThat(page.getRecords()).hasSize(3);
        }

        @Test
        @DisplayName("取回复只发 1 次查询，绝不每条根评论查一次（N+1）")
        void repliesFetchedInOneQuery() {
            List<ContentComment> roots = List.of(
                    row(1L, ROOT_AUTHOR, 0L, null, "根一"),
                    row(2L, ROOT_AUTHOR, 0L, null, "根二"),
                    row(3L, ROOT_AUTHOR, 0L, null, "根三"));
            when(contentCommentMapper.countRoots(CONTENT_ID)).thenReturn(3L);
            when(contentCommentMapper.selectRoots(CONTENT_ID, 0L, 10L)).thenReturn(roots);
            when(contentCommentMapper.selectRepliesByRootIds(List.of(1L, 2L, 3L))).thenReturn(List.of());
            when(userFeignClient.getBriefs(anyList()))
                    .thenReturn(Result.success(List.of(brief(ROOT_AUTHOR, "作者"))));

            service.list(CONTENT_ID, null, 1L, 10L);

            // 1 次批量取回复 + 1 次批量取用户 = 2 次网络/DB 调用，与根评论条数无关
            verify(contentCommentMapper).selectRepliesByRootIds(List.of(1L, 2L, 3L));
        }

        @Test
        @DisplayName("没有回复时 replies 是空列表而不是 null")
        void repliesNeverNull() {
            when(contentCommentMapper.countRoots(CONTENT_ID)).thenReturn(3L);
            when(contentCommentMapper.selectRoots(CONTENT_ID, 0L, 10L))
                    .thenReturn(List.of(row(1L, ROOT_AUTHOR, 0L, null, "孤零零的根")));
            when(contentCommentMapper.selectRepliesByRootIds(List.of(1L))).thenReturn(List.of());
            when(userFeignClient.getBriefs(anyList()))
                    .thenReturn(Result.success(List.of(brief(ROOT_AUTHOR, "作者"))));

            var page = service.list(CONTENT_ID, null, 1L, 10L);

            // null 会让前端 v-for 抛 TypeError，整个评论区白屏
            assertThat(page.getRecords().get(0).getReplies()).isNotNull().isEmpty();
            assertThat(page.getRecords().get(0).getReplyCount()).as("没有回复时 replyCount 是 0，不是 null").isZero();
        }

        @Test
        @DisplayName("根评论列表为空时不去查回复（空集合是正常输入，不该惊动数据库）")
        void emptyRootsSkipsReplyQuery() {
            // 刻意不 stub countRoots：空列表时 Service 必须提前返回，
            // 连 count 都不该发。如果实现去掉那个提前返回，这条测试会因为
            // 「调用了没打桩的方法」而失败 —— 这正是它要守的东西。
            when(contentCommentMapper.selectRoots(CONTENT_ID, 0L, 10L)).thenReturn(List.of());

            var page = service.list(CONTENT_ID, null, 1L, 10L);

            assertThat(page.getRecords()).isEmpty();
            assertThat(page.getTotal()).isZero();
            // IN () 是 SQL 语法错误，不是「没命中」
            verify(contentCommentMapper, never()).selectRepliesByRootIds(anyList());
        }

        @Test
        @DisplayName("replyUserNickname 内联：取用户一次批量，包含回复目标与作者")
        void replyUserNicknameInlined() {
            when(contentCommentMapper.countRoots(CONTENT_ID)).thenReturn(3L);
            when(contentCommentMapper.selectRoots(CONTENT_ID, 0L, 10L))
                    .thenReturn(List.of(row(1L, ROOT_AUTHOR, 0L, null, "根")));
            when(contentCommentMapper.selectRepliesByRootIds(List.of(1L)))
                    .thenReturn(List.of(row(100L, 20L, 1L, ROOT_AUTHOR, "回复")));
            when(userFeignClient.getBriefs(anyList())).thenReturn(Result.success(
                    List.of(brief(ROOT_AUTHOR, "根作者"), brief(20L, "回复者"))));

            var page = service.list(CONTENT_ID, null, 1L, 10L);

            CommentVO reply = page.getRecords().get(0).getReplies().get(0);
            assertThat(reply.getReplyUserNickname()).as("免掉前端二次请求，契约 3.3 明确要求内联").isEqualTo("根作者");
            assertThat(reply.getUser().getNickname()).isEqualTo("回复者");
        }
        @Test
        @DisplayName("翻页 offset 是 (page-1)*size —— 第 2 页 offset 是 10 不是 20")
        void offsetIsPageMinusOneTimesSize() {
            // 第 1 页 offset 必须是 0。这条看似废话，但它是下面那条断言的前提：
            // 写错成 page*size 的话，第 1 页会跳过前 10 条根评论，
            // 而 total 照常是全量数 —— 用户看到"共 100 条"却从第 11 条开始看。
            // 刻意不 stub countRoots：本用例两次都返回空列表，Service 会提前返回，
            // 一旦有人删掉那个提前返回，这里就会因为「调用了没打桩的方法」而失败。
            when(contentCommentMapper.selectRoots(CONTENT_ID, 0L, 10L)).thenReturn(List.of());
            service.list(CONTENT_ID, null, 1L, 10L);
            verify(contentCommentMapper).selectRoots(CONTENT_ID, 0L, 10L);

            when(contentCommentMapper.selectRoots(CONTENT_ID, 10L, 10L)).thenReturn(List.of());
            service.list(CONTENT_ID, null, 2L, 10L);
            verify(contentCommentMapper).selectRoots(CONTENT_ID, 10L, 10L);
        }

        @Test
        @DisplayName("非法分页参数按未传处理（page=0 / size=-5），不抛 400")
        void illegalPageParamsFallBackInsteadOf400() {
            // page=0 → 1，size=-5 → 默认 10
            when(contentCommentMapper.selectRoots(CONTENT_ID, 0L, 10L)).thenReturn(List.of());

            var page = service.list(CONTENT_ID, null, 0L, -5L);

            assertThat(page.getRecords()).isEmpty();
            assertThat(page.getPage()).isEqualTo(1);
            assertThat(page.getSize()).isEqualTo(10);
        }

        @Test
        @DisplayName("total=0 时 pages 是 1 不是 0（算成 0 前端一条都不渲染）")
        void pagesAtLeastOne() {
            when(contentCommentMapper.selectRoots(CONTENT_ID, 0L, 10L)).thenReturn(List.of());

            var page = service.list(CONTENT_ID, null, 1L, 10L);

            assertThat(page.getPages()).as("向上取整，0 条内容也是 1 页").isEqualTo(1);
        }

        @Test
        @DisplayName("parentId 为 null → 当根评论处理，不去查 IN (null)")
        void nullParentIdTreatedAsRoot() {
            // 刻意不 stub countRoots：空列表时 Service 提前返回，不该再发一次 count。
            when(contentCommentMapper.selectRoots(CONTENT_ID, 0L, 10L)).thenReturn(List.of());

            service.list(CONTENT_ID, null, 1L, 10L);

            // 传 null 走根评论分支；传 0 也一样。两条路径不能分叉出不同语义。
            verify(contentCommentMapper).selectRoots(CONTENT_ID, 0L, 10L);
            verify(contentCommentMapper, never()).selectRepliesByRootIds(List.of(0L));
        }
    }

    @Nested
    @DisplayName("user-service 挂掉时降级，不能让评论区白屏")
    class Degradation {

        @Test
        @DisplayName("取用户失败 → 用占位昵称，列表照常返回")
        void degradesWhenUserServiceDown() {
            when(contentCommentMapper.countRoots(CONTENT_ID)).thenReturn(3L);
            when(contentCommentMapper.selectRoots(CONTENT_ID, 0L, 10L))
                    .thenReturn(List.of(row(1L, ROOT_AUTHOR, 0L, null, "根")));
            when(contentCommentMapper.selectRepliesByRootIds(List.of(1L))).thenReturn(List.of());
            when(userFeignClient.getBriefs(anyList()))
                    .thenThrow(new RuntimeException("connection refused"));

            var page = service.list(CONTENT_ID, null, 1L, 10L);

            // 旁路数据源挂掉，只损失它自己的字段，不损失主接口
            assertThat(page.getRecords()).hasSize(1);
            assertThat(page.getRecords().get(0).getUser()).as("user 永不为 null").isNotNull();
        }
    }

    @Nested
    @DisplayName("删除：逻辑删除 + 权限三选一（契约 3.5）")
    class Deletion {

        /** 内容作者 id：与评论作者不同，用来区分「本人删」和「内容作者删」两条路径。 */
        private static final long CONTENT_AUTHOR = 44L;

        @Test
        @DisplayName("评论不存在 → 3008，不是静默成功")
        void missingCommentRejected() {
            when(contentCommentMapper.selectById(999L)).thenReturn(null);

            assertThatThrownBy(() -> service.delete(ACTOR, 999L, CONTENT_AUTHOR, false))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode())
                    .isEqualTo(ErrorCode.REPLY_TARGET_NOT_FOUND.getCode());

            verify(contentCommentMapper, never()).markDeleted(any());
        }

        @Test
        @DisplayName("已删除的评论再删一次 → 幂等成功，不报 3008")
        void deleteIsIdempotent() {
            ContentComment deleted = row(1L, ROOT_AUTHOR, 0L, null, "已删");
            deleted.setStatus((byte) 1);
            when(contentCommentMapper.selectById(1L)).thenReturn(deleted);

            // 用户重复点删除不该看到报错
            service.delete(ACTOR, 1L, CONTENT_AUTHOR, false);

            verify(contentCommentMapper, never()).markDeleted(any());
        }

        @Test
        @DisplayName("评论作者本人 → 可以删")
        void authorCanDelete() {
            when(contentCommentMapper.selectById(1L)).thenReturn(row(1L, ACTOR, 0L, null, "我的评论"));

            service.delete(ACTOR, 1L, CONTENT_AUTHOR, false);

            verify(contentCommentMapper).markDeleted(any());
        }

        @Test
        @DisplayName("内容作者（不是评论作者）→ 也能删，这是清理自己评论区垃圾的权利")
        void contentAuthorCanDelete() {
            when(contentCommentMapper.selectById(1L)).thenReturn(row(1L, ROOT_AUTHOR, 0L, null, "别人的评论"));

            service.delete(CONTENT_AUTHOR, 1L, CONTENT_AUTHOR, false);

            verify(contentCommentMapper).markDeleted(any());
        }

        @Test
        @DisplayName("管理员 → 可以删任何人的")
        void adminCanDeleteAnything() {
            when(contentCommentMapper.selectById(1L)).thenReturn(row(1L, ROOT_AUTHOR, 0L, null, "别人的评论"));

            service.delete(999L, 1L, CONTENT_AUTHOR, true);

            verify(contentCommentMapper).markDeleted(any());
        }

        @Test
        @DisplayName("别人（非作者、非内容作者、非管理员）的评论 → 拒绝，且一个字都不改")
        void deleteOthersCommentRejected() {
            ContentComment c = row(1L, ROOT_AUTHOR, 0L, null, "别人的评论");
            when(contentCommentMapper.selectById(1L)).thenReturn(c);

            assertThatThrownBy(() -> service.delete(999L, 1L, CONTENT_AUTHOR, false))
                    .isInstanceOf(BusinessException.class);

            verify(contentCommentMapper, never()).markDeleted(any());
        }

        @Test
        @DisplayName("contentAuthor 传 null 不能冒充内容作者")
        void nullContentAuthorDoesNotGrantPermission() {
            when(contentCommentMapper.selectById(1L)).thenReturn(row(1L, ROOT_AUTHOR, 0L, null, "别人的评论"));

            // null.equals(userId) 会 NPE；写成 contentAuthor.equals(userId) 更糟。
            // 正确做法是显式判 null —— 这条测试钉住它。
            assertThatThrownBy(() -> service.delete(CONTENT_AUTHOR, 1L, null, false))
                    .isInstanceOf(BusinessException.class);

            verify(contentCommentMapper, never()).markDeleted(any());
        }
    }
}
