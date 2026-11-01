package com.codemark.interaction.service;

import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.result.Result;
import com.codemark.interaction.dto.CommentCreateDTO;
import com.codemark.interaction.entity.ContentComment;
import com.codemark.interaction.mapper.ContentCommentMapper;
import com.codemark.interaction.service.impl.CommentAssembler;
import com.codemark.interaction.service.impl.ContentCommentServiceImpl;
import com.codemark.interaction.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * Day33 通道 C（Q13 方案 B）：评论计数的写侧接线（红测试）。
 *
 * <h3>为什么必须从 create / delete 入口断言</h3>
 * <p>「countRoots 能数对」不代表「发表评论会改计数」。这正是 Day27 抓到的同类问题：
 * 副作用方法本身是对的，但没有任何一条调用它的路径存在，于是接口 200、库里也有数据，
 * 只有 comment_count 永远是 0，且没有任何报错。</p>
 *
 * <p>Seam：{@code ContentCommentServiceImpl.create/delete} + 对 content-service 的那次
 * 计数调用。<b>不测 SQL</b>（SQL 在 {@code CommentCountSqlRedTest} 里用 H2 真表验）。</p>
 *
 * <p>Oracle：§2 B27–B29 / E29–E31 —— 只有根评论动计数；失败 fail-open 且<b>不重试</b>。</p>
 */
class CommentCountWriteRedTest {

    private static final long CONTENT_ID = 1920000000000000030L;
    private static final long ROOT_ID = 2109659174334242817L;
    private static final long COMMENT_ID = 2109659999999999999L;
    private static final long ACTOR = 1990000000000000002L;
    private static final long CONTENT_AUTHOR = 1990000000000000001L;

    private ContentCommentMapper commentMapper;
    private CommentAssembler commentAssembler;
    private NotificationService notificationService;
    private final List<InvocationOnMock> feignCalls = new ArrayList<>();
    private ContentCommentServiceImpl service;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(ContentComment.class);
    }

    @BeforeEach
    void setUp() {
        commentMapper = Mockito.mock(ContentCommentMapper.class);
        commentAssembler = Mockito.mock(CommentAssembler.class);
        notificationService = Mockito.mock(NotificationService.class);

        ContentFeignClient feign = Mockito.mock(ContentFeignClient.class, invocation -> {
            feignCalls.add(invocation);
            String name = invocation.getMethod().getName();
            if ("findContentAuthor".equals(name)) {
                return Result.success(CONTENT_AUTHOR);
            }
            if (name.toLowerCase().contains("commentcount")) {
                // 新端点的存在性由其它用例断言；这里只保证成功路径不抛
                return Result.success(1);
            }
            return null;
        });

        service = new ContentCommentServiceImpl(commentAssembler, notificationService, feign);
        ReflectionTestUtils.setField(service, "baseMapper", commentMapper);

        lenient().when(commentAssembler.byIds(any())).thenReturn(Map.<Long, UserBriefVO>of());
        lenient().doAnswer(invocation -> {
            ContentComment row = invocation.getArgument(0);
            if (row.getId() == null) {
                row.setId(COMMENT_ID);
            }
            return 1;
        }).when(commentMapper).insert(any());
        // 条件更新默认「本次真的删掉了」：计数 -1 必须由它驱动
        lenient().when(commentMapper.markDeleted(any())).thenReturn(1);
    }

    @Test
    @DisplayName("C11-4：发表根评论 → 必须调用一次评论计数 +1")
    void rootCommentIncrementsCount() {
        service.create(ACTOR, dto(null));

        assertThat(commentCountCalls())
                .as("🔴 这条路径曾整段不存在：评论发出去了，comment_count 永远是 0")
                .hasSize(1);
    }

    @Test
    @DisplayName("C11-4b：发表回复 → 一个计数都不动（口径只数根评论）")
    void replyDoesNotTouchCount() {
        when(commentMapper.selectById(ROOT_ID)).thenReturn(rootBy(ACTOR + 1));

        service.create(ACTOR, dto(ROOT_ID));

        assertThat(commentCountCalls())
                .as("回复不是根评论，不影响 comment_count；按全量评论计数会让列表数字翻倍")
                .isEmpty();
    }

    @Test
    @DisplayName("C11-5：计数调用超时 → 评论照常成功，且只尝试一次（不重试）")
    void countFailureIsFailOpenAndNotRetried() {
        ContentCommentServiceImpl failing = serviceWithCommentCountFailure();
        ReflectionTestUtils.setField(failing, "baseMapper", commentMapper);

        assertThatCode(() -> failing.create(ACTOR, dto(null)))
                .as("评论已经落库；让用户看到“评论失败”只会诱导他重发一条重复评论")
                .doesNotThrowAnyException();
        assertThat(commentCountCalls())
                .as("超时重试会把 +1 变成 +2；一次失败就放弃，交给对账")
                .hasSize(1);
    }

    @Test
    @DisplayName("C11-6：删除根评论 → 调用一次 -1；已删除再删 → 不再减")
    void deletingRootDecrementsOnce() {
        when(commentMapper.selectById(COMMENT_ID)).thenReturn(rootBy(ACTOR));
        service.delete(ACTOR, COMMENT_ID, CONTENT_AUTHOR, false);

        assertThat(commentCountCalls()).hasSize(1);

        ContentComment deleted = rootBy(ACTOR);
        deleted.setStatus((byte) 1);
        when(commentMapper.selectById(COMMENT_ID)).thenReturn(deleted);
        service.delete(ACTOR, COMMENT_ID, CONTENT_AUTHOR, false);

        assertThat(commentCountCalls())
                .as("幂等 early-return 之后不能再减，否则重复删除会把计数减穿")
                .hasSize(1);
    }

    @Test
    @DisplayName("C11-6b：删除回复 → 不动计数")
    void deletingReplyDoesNotDecrement() {
        ContentComment reply = rootBy(ACTOR);
        reply.setParentId(ROOT_ID);
        when(commentMapper.selectById(COMMENT_ID)).thenReturn(reply);

        service.delete(ACTOR, COMMENT_ID, CONTENT_AUTHOR, false);

        assertThat(commentCountCalls()).isEmpty();
    }

    // ------------------------------------------------------------------

    private ContentCommentServiceImpl serviceWithCommentCountFailure() {
        ContentFeignClient feign = Mockito.mock(ContentFeignClient.class, invocation -> {
            feignCalls.add(invocation);
            String name = invocation.getMethod().getName();
            if ("findContentAuthor".equals(name)) {
                return Result.success(CONTENT_AUTHOR);
            }
            if (name.toLowerCase().contains("commentcount")) {
                throw new IllegalStateException("content-service timeout");
            }
            return null;
        });
        return new ContentCommentServiceImpl(commentAssembler, notificationService, feign);
    }

    private List<InvocationOnMock> commentCountCalls() {
        List<InvocationOnMock> calls = new ArrayList<>();
        for (InvocationOnMock invocation : feignCalls) {
            if (invocation.getMethod().getName().toLowerCase().contains("commentcount")) {
                calls.add(invocation);
            }
        }
        return calls;
    }

    private static CommentCreateDTO dto(Long parentId) {
        return CommentCreateDTO.builder()
                .contentId(CONTENT_ID)
                .content("评论内容")
                .parentId(parentId)
                .build();
    }

    private static ContentComment rootBy(long userId) {
        ContentComment root = new ContentComment();
        root.setId(COMMENT_ID);
        root.setContentId(CONTENT_ID);
        root.setUserId(userId);
        root.setParentId(0L);
        root.setStatus((byte) 0);
        return root;
    }
}
