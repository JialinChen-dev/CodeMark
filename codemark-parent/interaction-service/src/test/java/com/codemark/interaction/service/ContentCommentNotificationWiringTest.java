package com.codemark.interaction.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.result.Result;
import com.codemark.interaction.dto.CommentCreateDTO;
import com.codemark.interaction.dto.CommentVO;
import com.codemark.interaction.entity.ContentComment;
import com.codemark.interaction.mapper.ContentCommentMapper;
import com.codemark.interaction.service.impl.CommentAssembler;
import com.codemark.interaction.service.impl.ContentCommentServiceImpl;
import com.codemark.interaction.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day27：评论的<b>通知写侧接线</b>。
 *
 * <h3>🔴 这条链路曾整段不存在</h3>
 * <p>{@code NotificationServiceImpl} 把三道过滤和幂等插入都写好了，
 * 但 interaction-service 的<b>主代码里没有任何地方调用它</b> ——
 * 只有测试和给审核通知用的 {@code InternalNotificationController} 用。
 * 症状：评论发出去成功（接口 200、库里确实有这行），
 * 而被回复者<b>永远收不到通知</b>，且<b>没有任何报错</b>。</p>
 *
 * <h3>为什么这个 bug 能藏这么久</h3>
 * <p>因为它<b>没有任何一层会变红</b>：</p>
 * <ul>
 *   <li>接口返回 200 —— 评论确实成功了；</li>
 *   <li>通知方法的单测全绿 —— 它们直接调 {@code notifyComment}，
 *       而那条路本来就是通的；</li>
 *   <li>没有任何测试断言「发表评论会导致产生一条通知」——
 *       <b>没有一个测试从 create 出发去看通知</b>。</li>
 * </ul>
 * <p><b>可复用的判据</b>：被测方法是 {@code notifyComment}，不代表
 * 「调用它的那条路径存在」。<b>副作用必须从入口断言，不能只测副作用本身。</b></p>
 */
@ExtendWith(MockitoExtension.class)
class ContentCommentNotificationWiringTest {

    private static final long CONTENT_ID = 1920000000000000030L;
    private static final long ROOT_ID = 2109659174334242817L;
    private static final long REPLY_TARGET = 2109148699565703169L; // 库里 nickname 为 NULL 的真实账号
    private static final long CONTENT_AUTHOR = 1990000000000000001L;
    private static final long ACTOR = 1990000000000000002L;
    /** 新建评论回填到的雪花 id。 */
    private static final long NEW_COMMENT_ID = 2109659999999999999L;

    @Mock
    private ContentCommentMapper contentCommentMapper;
    @Mock
    private CommentAssembler commentAssembler;
    @Mock
    private NotificationService notificationService;
    @Mock
    private ContentFeignClient contentFeignClient;

    @InjectMocks
    private ContentCommentServiceImpl service;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(ContentComment.class);
    }

    @BeforeEach
    void setUp() {
        // 组装与「找内容作者」都不是本类的被测对象，给个不会失败的默认：
        // 否则 byIds 里的 Feign 调用在单测里必然抛异常并走 catch 分支，
        // 日志里会多出一行看不懂的 warn，反而掩盖真正的断言失败。
        lenient().when(commentAssembler.byIds(any())).thenReturn(Map.of());
        lenient().when(contentFeignClient.findContentAuthor(anyLong()))
                .thenReturn(Result.success(CONTENT_AUTHOR));
        // ⚠️ 必须模拟主键回填：MyBatis-Plus 的 ASSIGN_ID 是在**真实** insert 里
        //   把雪花 id 写回实体的，mock mapper 不会做这件事。
        //   不模拟的话 comment.getId() 是 null，而通知要用它取评论摘要 ——
        //   这个测试第一次跑时就抓到了「id 依赖真实 insert 回填」这个隐含前提。
        lenient().doAnswer(inv -> {
            ContentComment c = inv.getArgument(0);
            if (c.getId() == null) {
                c.setId(NEW_COMMENT_ID);
            }
            return 1;
        }).when(contentCommentMapper).insert(any());
        ReflectionTestUtils.setField(service, "baseMapper", contentCommentMapper);
    }

    private static CommentCreateDTO dto(Long parentId) {
        // 用 builder：DTO 标了 @Builder 且没有无参构造器，new + setter 编译不过
        return CommentCreateDTO.builder()
                .contentId(CONTENT_ID)
                .content("回复内容")
                .parentId(parentId)
                .build();
    }

    private static ContentComment parent(Long userId) {
        ContentComment p = new ContentComment();
        p.setId(ROOT_ID);
        p.setContentId(CONTENT_ID);
        p.setUserId(userId);
        p.setParentId(0L);
        p.setStatus((byte) 0);
        return p;
    }

    @Test
    @DisplayName("🔴 回复某人 → 必须通知被回复者（这条曾整段没接线）")
    void replyNotifiesReplyTarget() {
        when(contentCommentMapper.selectById(ROOT_ID)).thenReturn(parent(REPLY_TARGET));

        CommentVO vo = service.create(ACTOR, dto(ROOT_ID));

        verify(notificationService).notifyComment(
                eq(REPLY_TARGET),
                eq(ACTOR),
                eq(CONTENT_ID),
                eq(vo.getId()));
    }

    @Test
    @DisplayName("回复时只通知被回复者，不再叠加通知内容作者")
    void replyDoesNotAlsoNotifyContentAuthor() {
        when(contentCommentMapper.selectById(ROOT_ID)).thenReturn(parent(REPLY_TARGET));
        // 内容作者查询不该被发起：两个人对话不该让内容作者收到一串与自己无关的通知
        verify(contentFeignClient, never()).findContentAuthor(anyLong());

        service.create(ACTOR, dto(ROOT_ID));

        verify(notificationService, never()).notifyComment(
                eq(CONTENT_AUTHOR),
                anyLong(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("根评论 → 通知内容作者")
    void rootCommentNotifiesContentAuthor() {
        CommentVO vo = service.create(ACTOR, dto(null));

        verify(notificationService).notifyComment(
                eq(CONTENT_AUTHOR),   // receiver = 内容作者
                eq(ACTOR),            // actor    = 评论者（不是 receiver，否则被"自己不通知"吞掉）
                eq(CONTENT_ID),       // related  = contentId，前端拿它跳内容详情
                eq(vo.getId()));      // commentId：只用于取摘要
    }

    @Test
    @DisplayName("查不到内容作者时跳过通知，不给 id=0 之类的哨兵发通知")
    void rootCommentSkipsWhenAuthorUnknown() {
        when(contentFeignClient.findContentAuthor(anyLong()))
                .thenReturn(Result.success(null));

        service.create(ACTOR, dto(null));

        // 宁可没有通知，也不要给收件人=0 发一条 —— 用户根本看不到它，却污染了数据
        verify(notificationService, never()).notifyComment(anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("🔴 通知发不出去不能让评论失败（fail-open）")
    void notificationFailureDoesNotFailComment() {
        when(contentCommentMapper.selectById(ROOT_ID)).thenReturn(parent(REPLY_TARGET));
        doThrow(new RuntimeException("notification table down"))
                .when(notificationService).notifyComment(anyLong(), anyLong(), anyLong(), anyLong());

        // 评论已落库；此时抛异常会让用户以为白写了并重发 → 库里多一条重复评论
        assertThatCode(() -> service.create(ACTOR, dto(ROOT_ID)))
                .as("通知是旁路，评论本身必须照样成功")
                .doesNotThrowAnyException();

        ArgumentCaptor<ContentComment> inserted = ArgumentCaptor.forClass(ContentComment.class);
        verify(contentCommentMapper).insert(inserted.capture());
        assertThat(inserted.getValue().getContent()).isEqualTo("回复内容");
    }

    @Test
    @DisplayName("查询内容作者本身抛异常时也不能让评论失败")
    void authorLookupFailureDoesNotFailComment() {
        when(contentFeignClient.findContentAuthor(anyLong()))
                .thenThrow(new RuntimeException("content-service down"));

        assertThatCode(() -> service.create(ACTOR, dto(null))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("回复自己的评论被拒时（3009），不发任何通知")
    void selfReplyRejectedWithoutNotification() {
        when(contentCommentMapper.selectById(ROOT_ID)).thenReturn(parent(ACTOR));

        assertThatThrownBy(() -> service.create(ACTOR, dto(ROOT_ID)))
                .isInstanceOf(BusinessException.class);
        verify(notificationService, never()).notifyComment(anyLong(), anyLong(), anyLong(), anyLong());
    }
}
