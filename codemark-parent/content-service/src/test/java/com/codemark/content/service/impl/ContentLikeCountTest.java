package com.codemark.content.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.content.entity.Content;
import com.codemark.content.mapper.ContentMapper;
import com.codemark.content.service.ContentStatusMachine;
import com.codemark.content.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * Day21 计数：<b>Service 编排层</b>（mapper 用替身）。
 *
 * <p>Seam：{@link ContentServiceImpl} 的三个计数方法。这里验的是
 * 「<b>影响行数</b>怎么被翻译成结果」—— 而防负数的 SQL 正确性在
 * {@code ContentLikeCountSqlIntegrationTest}（H2 真表）里验。
 * 两层分开的原因：把SQL 写错（比如漏了 AND like_count &gt; 0）时，
 * 本文件的 mock 测试察觉不到 —— 它只看见「我调了 mapper，返回 1」。</p>
 */
@ExtendWith(MockitoExtension.class)
class ContentLikeCountTest {

    private static final long CONTENT_ID = 900L;

    @Mock
    private ContentMapper contentMapper;

    @InjectMocks
    private ContentServiceImpl contentService;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(Content.class);
    }

    @BeforeEach
    void injectBaseMapper() {
        ReflectionTestUtils.setField(contentService, "baseMapper", contentMapper);
        // Day26：计数方法成功后会发缓存失效事件；@InjectMocks 走构造注入，
        // eventPublisher 字段注入不进来，手动塞一个 mock（这里的 seam 是计数，不是事件内容）
        ReflectionTestUtils.setField(contentService, "eventPublisher",
                org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class));
    }

    @Test
    @DisplayName("自增：影响 1 行 → 返回最新计数")
    void addReturnsUpdatedCount() {
        when(contentMapper.addLikeCount(eq(CONTENT_ID), anyInt())).thenReturn(1);
        when(contentMapper.selectLikeCount(CONTENT_ID)).thenReturn(43);

        assertThat(contentService.addLikeCount(CONTENT_ID, 1)).isEqualTo(43);
    }

    @Test
    @DisplayName("自增：影响 0 行 + 回读为 null = 内容不存在 → 抛 2001")
    void addThrowsWhenContentMissing() {
        when(contentMapper.addLikeCount(eq(CONTENT_ID), anyInt())).thenReturn(0);
        // lenient：回读这条分支是「0 行 → 分类」修好之后才会真的走到，
        // 现在实现还不回读，严格模式下会被判成无用打桩
        lenient().when(contentMapper.selectById(CONTENT_ID)).thenReturn(null);

        assertThatThrownBy(() -> contentService.addLikeCount(CONTENT_ID, 1))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.CONTENT_NOT_FOUND.getCode());
    }

    /**
     * 业务要求（决策 4 + 方案B）：<b>待审核 / 已下架的内容不允许被点赞</b> ——
     * 点赞是用来给广大用户展现的，给待审核作品点赞没有意义。
     *
     * <p>预期值「2002」来自既有错误码表本身（2002 就是「内容不可见」），
     * 不是从实现反推的：影响 0 行有两种成因，必须靠回读内容当前状态区分，
     * 「不存在」和「存在但不可见」要给不同的码，否则前端没法提示对的话。</p>
     */
    @Test
    @DisplayName("自增：影响 0 行 + 回读为已下架 → 抛 2002（内容存在但不可见）")
    void addThrowsForbiddenWhenOffShelf() {
        when(contentMapper.addLikeCount(eq(CONTENT_ID), anyInt())).thenReturn(0);
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(contentWithStatus(ContentStatusMachine.OFF_SHELF));

        assertThatThrownBy(() -> contentService.addLikeCount(CONTENT_ID, 1))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.CONTENT_FORBIDDEN.getCode());
    }

    @Test
    @DisplayName("自增：影响 0 行 + 回读为待审核 → 同样抛 2002")
    void addThrowsForbiddenWhenPending() {
        when(contentMapper.addLikeCount(eq(CONTENT_ID), anyInt())).thenReturn(0);
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(contentWithStatus(ContentStatusMachine.PENDING));

        assertThatThrownBy(() -> contentService.addLikeCount(CONTENT_ID, 1))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.CONTENT_FORBIDDEN.getCode());
    }

    private Content contentWithStatus(byte status) {
        Content content = new Content();
        content.setId(CONTENT_ID);
        content.setStatus(status);
        return content;
    }

    @Test
    @DisplayName("自减：内容存在但计数已为 0 → 返回 0，不抛异常")
    void decreaseStopsAtZero() {
        when(contentMapper.subLikeCountWherePositive(CONTENT_ID)).thenReturn(0);
        when(contentMapper.selectLikeCount(CONTENT_ID)).thenReturn(0);

        assertThat(contentService.subLikeCount(CONTENT_ID)).isZero();
    }

    @Test
    @DisplayName("自减：影响 0 行且内容不存在 → 抛 2001（必须能与「计数为 0」区分）")
    void decreaseDistinguishesMissingContentFromZeroCount() {
        // 影响 0 行有两种可能：内容不存在，或计数已经是 0。
        // 不回读一次就分不出来 —— 而这两种该返回的结果完全不同（异常 vs 0）。
        when(contentMapper.subLikeCountWherePositive(CONTENT_ID)).thenReturn(0);
        when(contentMapper.selectLikeCount(CONTENT_ID)).thenReturn(null);

        assertThatThrownBy(() -> contentService.subLikeCount(CONTENT_ID))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.CONTENT_NOT_FOUND.getCode());
    }

    @Test
    @DisplayName("只读：内容不存在也返回 0，不抛异常（幂等路径要的是数字不是异常）")
    void readCountToleratesMissingContent() {
        when(contentMapper.selectLikeCount(CONTENT_ID)).thenReturn(null);

        assertThat(contentService.getLikeCount(CONTENT_ID)).isZero();
    }
}