package com.codemark.content.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.InteractionFeignClient;
import com.codemark.common.result.Result;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link LikeStatusAssembler} 单测 —— 决策①「降级方向」的可执行版本。
 *
 * <p>Seam：assembler 的公开方法。Feign 替身，因为要验的是
 * 「失败时返回什么」这个决策，不是网络。</p>
 *
 * <h3>这些用例在防什么</h3>
 * <ul>
 *   <li><b>抛异常</b>：interaction 挂了就让整个详情页500。用户点进页面是为了看内容，
 *       点赞态只是颗按钮亮不亮 —— 拿主功能换旁路字段，方向反了。</li>
 *   <li><b>忘了判 Result</b>：Feign 不抛异常，只把失败装进 code。
 *       只写 try-catch 不查 isSuccess，会把「失败 Result」当成「空数据」之外的第四种情况漏掉。</li>
 *   <li><b>未登录还发请求</b>：没有用户就没有「我点过什么」，纯浪费一次往返。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class LikeStatusAssemblerTest {

    private static final Long USER_ID = 7L;
    private static final Long CONTENT_ID = 300L;

    @Mock
    private InteractionFeignClient interactionFeignClient;

    @InjectMocks
    private LikeStatusAssembler assembler;

    @Nested
    @DisplayName("正常路径")
    class Happy {

        @Test
        @DisplayName("点过 → liked=true")
        void likedWhenInSubset() {
            when(interactionFeignClient.listLikedContentIds(USER_ID, List.of(CONTENT_ID)))
                    .thenReturn(Result.success(List.of(CONTENT_ID)));

            assertThat(assembler.isLiked(USER_ID, CONTENT_ID)).isTrue();
        }

        @Test
        @DisplayName("没点过 → liked=false（不在子集里）")
        void notLikedWhenAbsentFromSubset() {
            when(interactionFeignClient.listLikedContentIds(USER_ID, List.of(CONTENT_ID)))
                    .thenReturn(Result.success(List.of()));

            assertThat(assembler.isLiked(USER_ID, CONTENT_ID)).isFalse();
        }

        @Test
        @DisplayName("批量：返回命中子集，调用方自己按 id 判断")
        void returnsLikedSubset() {
            when(interactionFeignClient.listLikedContentIds(eq(USER_ID), anyList()))
                    .thenReturn(Result.success(List.of(300L, 302L)));

            Set<Long> liked = assembler.likedIds(USER_ID, List.of(300L, 301L, 302L));

            assertThat(liked).containsExactlyInAnyOrder(300L, 302L);
            // 批量契约的核心价值：内容再多也只有一次往返
            verify(interactionFeignClient).listLikedContentIds(eq(USER_ID), anyList());
        }
    }

    @Nested
    @DisplayName("降级方向：它挂了只该让按钮不高亮")
    class Degrade {

        @Test
        @DisplayName("Feign 抛异常 → liked=false，且绝不外抛")
        void swallowsFeignException() {
            when(interactionFeignClient.listLikedContentIds(anyLong(), anyList()))
                    .thenThrow(new RuntimeException("Connection refused: interaction-service"));

            assertThat(assembler.isLiked(USER_ID, CONTENT_ID)).isFalse();
        }

        @Test
        @DisplayName("Feign 返回失败 Result → liked=false（失败装在 code 里，不抛异常）")
        void degradesOnFailedResult() {
            when(interactionFeignClient.listLikedContentIds(anyLong(), anyList()))
                    .thenReturn(Result.fail(ErrorCode.DOWNSTREAM_UNAVAILABLE));

            assertThat(assembler.isLiked(USER_ID, CONTENT_ID)).isFalse();
        }

        @Test
        @DisplayName("code=200 但 data 为 null → 也要降级（对端返回了非法响应体）")
        void degradesOnSuccessWithNullData() {
            when(interactionFeignClient.listLikedContentIds(anyLong(), anyList()))
                    .thenReturn(Result.success(null));

            // 只判 isSuccess 的话这里会 NPE（getData() 返回 null → Set.copyOf(null)）
            assertThat(assembler.isLiked(USER_ID, CONTENT_ID)).isFalse();
        }

        @Test
        @DisplayName("返回 null（bean 被MockBean替换等边缘情况）→ 也不炸")
        void degradesOnNullResult() {
            when(interactionFeignClient.listLikedContentIds(anyLong(), anyList())).thenReturn(null);

            assertThat(assembler.isLiked(USER_ID, CONTENT_ID)).isFalse();
        }

        @Test
        @DisplayName("data 为 null → 空集合，不返回 null 给调用方")
        void degradesOnNullData() {
            when(interactionFeignClient.listLikedContentIds(anyLong(), anyList()))
                    .thenReturn(Result.success(null));

            assertThat(assembler.likedIds(USER_ID, List.of(CONTENT_ID))).isEmpty();
        }

        @Test
        @DisplayName("降级时调用方拿到的仍是可用值：详情页不 500，只有 liked 是 false")
        void degradeDoesNotPropagateBusinessException() {
            when(interactionFeignClient.listLikedContentIds(anyLong(), anyList()))
                    .thenThrow(new BusinessException(ErrorCode.DOWNSTREAM_UNAVAILABLE));

            org.assertj.core.api.Assertions.assertThatCode(
                    () -> assembler.isLiked(USER_ID, CONTENT_ID)).doesNotThrowAnyException();
        }
    }

    @Nested
    @DisplayName("未登录")
    class Anonymous {

        @Test
        @DisplayName("userId 为 null → 直接 false，一个网络请求都不发")
        void shortCircuitsWithoutCallingFeign() {
            assertThat(assembler.isLiked(null, CONTENT_ID)).isFalse();

            // 这是本组的重点：省下的不是「一点点开销」，而是一条本来就无意义的查询
            verifyNoInteractions(interactionFeignClient);
        }

        @Test
        @DisplayName("批量版同样短路（列表页全未登录时不发 N 次）")
        void batchShortCircuitsToo() {
            assertThat(assembler.likedIds(null, List.of(300L, 301L))).isEmpty();

            verify(interactionFeignClient, never()).listLikedContentIds(any(), anyList());
        }
    }

    @Nested
    @DisplayName("空入参")
    class EmptyInput {

        @Test
        @DisplayName("contentIds 为空 → 不查库（IN () 是语法错误，不是「没命中」）")
        void shortCircuitsOnEmptyContentIds() {
            assertThat(assembler.likedIds(USER_ID, List.of())).isEmpty();

            verifyNoInteractions(interactionFeignClient);
        }
    }
}