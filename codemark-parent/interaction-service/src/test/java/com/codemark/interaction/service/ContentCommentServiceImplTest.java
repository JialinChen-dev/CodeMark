package com.codemark.interaction.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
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
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day22 L1：两层回复的「折叠」，以及折叠带来的三条边界。
 *
 * <p>Seam：{@link ContentCommentService} 的公开方法（已与用户确认）。
 * 测的是<b>存进去那一行的 {@code parentId / replyUserId}</b> —— 这是整个 Day22 的心脏：
 * 结构上只挂两级，但记住"实际回复的是谁"。Mapper 替身，因为要验的是归一化规则本身，
 * 不是 SQL。</p>
 *
 * <h3>为什么这条必须钉死（去掉会出什么事）</h3>
 * <p>数据结构是「根评论 A → 回复 B」。用户点 B 的"回复"按钮，传入 B 的 id：</p>
 * <table border="1">
 *   <caption>折叠规则</caption>
 *   <tr><th>传入</th><th>存入 parentId</th><th>存入 replyUserId</th></tr>
 *   <tr><td>A（根评论）</td><td>A</td><td>A 的作者</td></tr>
 *   <tr><td>B（B 是 A 的回复）</td><td><b>A（归一！）</b></td><td><b>B 的作者</b></td></tr>
 * </table>
 * <ul>
 *   <li>若 {@code parent_id} 存 B 的 id → 变成第三层，页面结构塌掉，
 *       而且列表查询"按 parent_id 找回复"会永远找不到这条 —— 它挂在了一个
 *       被当成"根"的 B 下面。</li>
 *   <li>若 {@code reply_user_id} 存 A 的作者 → 界面显示"回复 @A"，
 *       但用户明明点的是 B 的回复按钮，@ 错了人。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class ContentCommentServiceImplTest {

    private static final long CONTENT_ID = 500L;
    private static final long ROOT_ID = 100L;
    private static final long REPLY_ID = 101L;
    private static final long ROOT_AUTHOR = 11L;
    private static final long REPLY_AUTHOR = 22L;
    private static final long ACTOR = 33L;

    @Mock
    private ContentCommentMapper contentCommentMapper;

    /**
     * create 现在会走一次出参组装（取评论者与被回复者的昵称）。
     * 这个类测的是<b>折叠规则</b>，组装不是被测对象，所以给它一个空实现 ——
     * 让「组装需要跨服务」这件事不会挡住「折叠怎么存」的断言。
     *
     * <p>刻意 mock 而不是不 mock：不 mock 的话 byIds 里的 Feign 调用
     * 在单测里必然失败并走 catch 分支，测试虽然还能过，
     * 但日志里会多出一行看不懂的 warn，掩盖真正的失败。</p>
     */
    @Mock
    private CommentAssembler commentAssembler;

    @BeforeEach
    void stubAssembler() {
        org.mockito.Mockito.lenient()
                .when(commentAssembler.byIds(org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.util.Map.of());
    }

    @InjectMocks
    private ContentCommentServiceImpl service;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(ContentComment.class);
    }

    @BeforeEach
    void injectBaseMapper() {
        // ServiceImpl 的 baseMapper 是继承来的 protected 字段，Mockito 的构造器注入覆盖不到，显式塞进去
        ReflectionTestUtils.setField(service, "baseMapper", contentCommentMapper);
    }

    /** 构造一条未删除的评论行。 */
    private static ContentComment row(Long id, Long userId, Long parentId, Long replyUserId) {
        ContentComment c = new ContentComment();
        c.setId(id);
        c.setContentId(CONTENT_ID);
        c.setUserId(userId);
        c.setParentId(parentId);
        c.setReplyUserId(replyUserId);
        c.setContent("原始内容");
        c.setStatus((byte) 0);
        return c;
    }

    /** 抓取真正被 insert 的那一行 —— 断言落在数据上，不是落在 mock 调用次数上。 */
    private ContentComment captureInserted() {
        ArgumentCaptor<ContentComment> captor = ArgumentCaptor.forClass(ContentComment.class);
        verify(contentCommentMapper).insert(captor.capture());
        return captor.getValue();
    }

    @Nested
    @DisplayName("两层折叠：parentId 存根、replyUserId 存真实被回复者")
    class Folding {

        @Test
        @DisplayName("回复根评论 → parentId 就是它自己，replyUserId 是它的作者")
        void replyToRootStoresRootAsParent() {
            when(contentCommentMapper.selectById(ROOT_ID)).thenReturn(row(ROOT_ID, ROOT_AUTHOR, 0L, null));

            service.create(ACTOR, com.codemark.interaction.dto.CommentCreateDTO.builder()
                    .contentId(CONTENT_ID).content("回复根评论").parentId(ROOT_ID).build());

            ContentComment saved = captureInserted();
            assertThat(saved.getParentId()).as("根评论的 parentId 就是它自己").isEqualTo(ROOT_ID);
            assertThat(saved.getReplyUserId()).as("replyUserId 记的是根评论作者").isEqualTo(ROOT_AUTHOR);
        }

        @Test
        @DisplayName("回复一条回复 → parentId 归一到根评论，replyUserId 仍是那层回复的作者")
        void replyToReplyNormalizesParentToRoot() {
            // REPLY_ID 的 parent_id 已经是 ROOT_ID，即它自己就是「第二层」
            when(contentCommentMapper.selectById(REPLY_ID)).thenReturn(row(REPLY_ID, REPLY_AUTHOR, ROOT_ID, ROOT_AUTHOR));

            service.create(ACTOR, com.codemark.interaction.dto.CommentCreateDTO.builder()
                    .contentId(CONTENT_ID).content("回复回复").parentId(REPLY_ID).build());

            ContentComment saved = captureInserted();
            // ↓ 这就是 Day22 的 L1 核心两行
            assertThat(saved.getParentId())
                    .as("必须归一到根评论 ROOT_ID，存 REPLY_ID 会变成第三层且永远查不到")
                    .isEqualTo(ROOT_ID);
            assertThat(saved.getReplyUserId())
                    .as("replyUserId 仍记真实被回复者 REPLY_AUTHOR，界面才能显示「回复 @B」")
                    .isEqualTo(REPLY_AUTHOR);
        }

        @Test
        @DisplayName("parentId 不传或传 0 → 建根评论，parentId 落 0 哨兵值而不是 null")
        void rootCommentUsesZeroSentinel() {
            service.create(ACTOR, com.codemark.interaction.dto.CommentCreateDTO.builder()
                    .contentId(CONTENT_ID).content("根评论").build());

            ContentComment saved = captureInserted();
            // DDL 是 NOT NULL DEFAULT 0。用 null 会直接撞 BadSqlGrammarException，
            // 而单测如果 mock 掉 mapper 就永远发现不了。
            assertThat(saved.getParentId()).as("根评论用 0 作哨兵值，不落 null").isEqualTo(0L);
            assertThat(saved.getReplyUserId()).as("根评论没有回复目标").isNull();
            verify(contentCommentMapper, never()).selectById(anyLong());
        }
    }

    @Nested
    @DisplayName("折叠带来的三条边界（契约 3.4）")
    class Boundaries {

        @Test
        @DisplayName("回复自己 → 3009，且一个字都不许落库")
        void replyToSelfRejected() {
            when(contentCommentMapper.selectById(ROOT_ID)).thenReturn(row(ROOT_ID, ACTOR, 0L, null));

            assertThatThrownBy(() -> service.create(ACTOR, com.codemark.interaction.dto.CommentCreateDTO.builder()
                    .contentId(CONTENT_ID).content("回复自己").parentId(ROOT_ID).build()))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(ErrorCode.CANNOT_REPLY_SELF.getCode());

            verify(contentCommentMapper, never()).insert(any());
        }

        @Test
        @DisplayName("父评论不存在 → 3008，不能挂到不存在的父级上（否则成孤儿数据）")
        void missingParentRejected() {
            when(contentCommentMapper.selectById(anyLong())).thenReturn(null);

            assertThatThrownBy(() -> service.create(ACTOR, com.codemark.interaction.dto.CommentCreateDTO.builder()
                    .contentId(CONTENT_ID).content("孤儿").parentId(999L).build()))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(ErrorCode.REPLY_TARGET_NOT_FOUND.getCode());

            verify(contentCommentMapper, never()).insert(any());
        }

        @Test
        @DisplayName("父评论已被逻辑删除 → 同样 3008")
        void deletedParentRejected() {
            ContentComment deleted = row(ROOT_ID, ROOT_AUTHOR, 0L, null);
            deleted.setStatus((byte) 1);
            when(contentCommentMapper.selectById(ROOT_ID)).thenReturn(deleted);

            assertThatThrownBy(() -> service.create(ACTOR, com.codemark.interaction.dto.CommentCreateDTO.builder()
                    .contentId(CONTENT_ID).content("挂到墓碑上").parentId(ROOT_ID).build()))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(ErrorCode.REPLY_TARGET_NOT_FOUND.getCode());

            verify(contentCommentMapper, never()).insert(any());
        }
    }
}
