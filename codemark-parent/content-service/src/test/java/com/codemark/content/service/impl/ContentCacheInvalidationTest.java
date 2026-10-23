package com.codemark.content.service.impl;

import com.codemark.common.cache.CacheChangeType;
import com.codemark.common.event.ContentChangedEvent;
import com.codemark.content.entity.Content;
import com.codemark.content.mapper.ContentMapper;
import com.codemark.content.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Day26：<b>写路径必须让缓存失效</b>（A9 / A10 + E1）。
 *
 * <p><b>Seam</b>：{@link ContentServiceImpl} 的两个计数写方法
 * （{@code addLikeCount} / {@code subLikeCount}）。审核路径的失效在
 * {@code ContentReviewInvalidationTimingTest} 里单测（要操纵事务时机，机制不同）。</p>
 *
 * <h3>预期来源（独立于实现，来自验收契约 E1）</h3>
 * <p>写路径对缓存只做一件事：<b>通知失效</b>。不写新值（那是 Cache-Aside 的定义）。
 * 所以这里的断言全部是「有没有发出失效通知、通知里带的定位信息对不对」。</p>
 *
 * <h3>为什么断言的是「事件内容」而不是「缓存里剩什么」</h3>
 * <p>「缓存里剩什么」是缓存组件自己的职责，已在 {@code ContentDetailCacheTest} 覆盖。
 * 这里重复验一遍只会把两个组件耦在一起 —— 一个改了序列化方式，另一个就假变红。
 * 各验各的，坏处是「一个发错了事件但对方能容忍」没人发现；
 * 好处是变更影响面小，且每条断言都在自己那层的职责内。</p>
 */
@ExtendWith(MockitoExtension.class)
class ContentCacheInvalidationTest {

    private static final Long CONTENT_ID = 900L;

    @Mock
    private ContentMapper contentMapper;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    private ContentServiceImpl service;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(Content.class);
    }

    @BeforeEach
    void setUp() {
        service = new ContentServiceImpl(null, null, null, null, null, null, null);
        ReflectionTestUtils.setField(service, "baseMapper", contentMapper);
        ReflectionTestUtils.setField(service, "eventPublisher", eventPublisher);
    }

    private ContentChangedEvent captureEvent() {
        ArgumentCaptor<ContentChangedEvent> captor = ArgumentCaptor.forClass(ContentChangedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        return captor.getValue();
    }

    // ============================================================
    @Nested
    @DisplayName("A10 / E1：点赞数变更必须通知缓存失效")
    class LikeCountInvalidation {

        @Test
        @DisplayName("🔴 addLikeCount → 发出失效通知")
        void addLikeCountNotifiesInvalidation() {
            when(contentMapper.addLikeCount(eq(CONTENT_ID), anyInt())).thenReturn(1);
            when(contentMapper.selectLikeCount(CONTENT_ID)).thenReturn(43);

            service.addLikeCount(CONTENT_ID, 1);

            verify(eventPublisher).publishEvent(any(ContentChangedEvent.class));
        }

        @Test
        @DisplayName("🔴 subLikeCount → 发出失效通知")
        void subLikeCountNotifiesInvalidation() {
            when(contentMapper.subLikeCountWherePositive(CONTENT_ID)).thenReturn(1);
            when(contentMapper.selectLikeCount(CONTENT_ID)).thenReturn(42);

            service.subLikeCount(CONTENT_ID);

            verify(eventPublisher).publishEvent(any(ContentChangedEvent.class));
        }

        @Test
        @DisplayName("🔴 通知里必须带 contentId —— 失效找不到目标等于没失效")
        void eventCarriesContentId() {
            when(contentMapper.addLikeCount(eq(CONTENT_ID), anyInt())).thenReturn(1);
            when(contentMapper.selectLikeCount(CONTENT_ID)).thenReturn(43);

            service.addLikeCount(CONTENT_ID, 1);

            assertThat(captureEvent().contentId()).isEqualTo(CONTENT_ID);
        }

        @Test
        @DisplayName("🔴 通知里的变更类型必须是 LIKE_COUNT（日志级别与告警按它分）")
        void eventCarriesChangeType() {
            when(contentMapper.addLikeCount(eq(CONTENT_ID), anyInt())).thenReturn(1);
            when(contentMapper.selectLikeCount(CONTENT_ID)).thenReturn(43);

            service.addLikeCount(CONTENT_ID, 1);

            assertThat(captureEvent().changeType()).isEqualTo(CacheChangeType.LIKE_COUNT);
        }

        @Test
        @DisplayName("🔴 影响 0 行（内容不存在）→ 2001，且不发通知")
        void failedUpdateSendsNoEvent() {
            when(contentMapper.addLikeCount(eq(CONTENT_ID), anyInt())).thenReturn(0);

            assertThatThrownBy(() -> service.addLikeCount(CONTENT_ID, 1))
                    .isInstanceOfSatisfying(com.codemark.common.exception.BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(2001));

            verify(eventPublisher, never()).publishEvent(any(ContentChangedEvent.class));
        }

        @Test
        @DisplayName("⚠️ 只读计数 getLikeCount 不发通知（读路径不该触发写副作用）")
        void readOnlyCountSendsNoEvent() {
            when(contentMapper.selectLikeCount(CONTENT_ID)).thenReturn(43);

            service.getLikeCount(CONTENT_ID);

            verifyNoInteractions(eventPublisher);
        }
    }

    // ============================================================
    @Nested
    @DisplayName("变更类型的取值集合只声明一次")
    class ChangeTypeContract {

        @Test
        @DisplayName("🔴 CacheChangeType 必须同时含 LIKE_COUNT 与 REVIEW")
        void changeTypeCoversAllWriters() {
            var names = Arrays.stream(CacheChangeType.values()).map(Enum::name).toList();

            assertThat(names)
                    .as("漏一个变更类型 = 那种写路径悄悄不失效，且没有任何报错。"
                            + "这是白名单型校验的通用坑：case 0,1,2,3 加了新枚举就静默退化成不处理")
                    .contains("LIKE_COUNT", "REVIEW");
        }

        @Test
        @DisplayName("🔴 变更类型不能是空枚举（只有一个值说明它其实是布尔量，该用 boolean）")
        void changeTypeIsNotOverloaded() {
            assertThat(CacheChangeType.values())
                    .as("若最终只剩一种类型，事件就不该存在，直接在写路径调 evict 更简单")
                    .hasSizeGreaterThan(1);
        }
    }
}
