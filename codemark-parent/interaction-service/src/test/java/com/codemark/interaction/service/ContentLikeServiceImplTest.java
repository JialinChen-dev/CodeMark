package com.codemark.interaction.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.feign.ContentLikeOutcomeVO;
import com.codemark.common.result.Result;
import com.codemark.interaction.dto.LikeResultVO;
import com.codemark.interaction.entity.ContentLike;
import com.codemark.interaction.config.KafkaPublishProperties;
import com.codemark.interaction.mapper.ContentLikeMapper;
import com.codemark.interaction.messaging.KafkaEventPublisher;
import com.codemark.interaction.service.impl.ContentLikeServiceImpl;
import com.codemark.interaction.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day21 L1 手写部分：点赞的幂等 + 计数的原子性。
 *
 * <p>Seam：{@link ContentLikeService} 的公开方法。Feign 客户端与 Mapper 都替身，
 * 因为这里要验的是「Service 编排的顺序与翻译」，不是 SQL 本身
 * （SQL 的正确性由 ContentLikeIntegrationTest 在真库上验）。</p>
 *
 * <h3>这些用例在防什么</h3>
 * <ul>
 *   <li><b>重复点赞</b>：必须返回成功（幂等，见 ADR-018 决策 B）而不是抛 3001，
 *       并且<b>绝不能</b>再去改计数（否则计数会双加）。</li>
 *   <li><b>并发窗口</b>：前置查询通过但 INSERT 撞 1062 —— 这是唯一能真正拦住重复的路径，
 *       必须在 Service 层被翻译成同样的成功语义。</li>
 *   <li><b>计数只 +1 一次</b>：无论走哪条路径，改计数都只能发生一次。</li>
 *   <li><b>取消点赞的防负数</b>：计数已经是 0 时不许再减，且仍返回 liked=false。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class ContentLikeServiceImplTest {

    private static final long CONTENT_ID = 500L;
    private static final long USER_ID = 7L;

    @Mock
    private ContentLikeMapper contentLikeMapper;
    @Mock
    private ContentFeignClient contentFeignClient;
    @Mock
    private NotificationService notificationService;
    /** Day33：新增的两个构造依赖；默认 enabled=false，走 Day21 原同步路径 */
    @Mock
    private KafkaPublishProperties kafkaProperties;
    @Mock
    private KafkaEventPublisher eventPublisher;

    @InjectMocks
    private ContentLikeServiceImpl service;

    /** 内容侧点赞成功的返回值：计数 + 内容作者（作者参与发通知） */
    private static Result<ContentLikeOutcomeVO> likeSucceeded(int likeCount) {
        ContentLikeOutcomeVO outcome = new ContentLikeOutcomeVO();
        outcome.setLikeCount(likeCount);
        outcome.setAuthorId(9L);
        return Result.success(outcome);
    }

    @BeforeAll
    static void initMpMetadata() {
        // MP 的 lambdaQuery() 依赖 TableInfo，纯 Mockito 环境没有，得手动初始化一次
        MybatisPlusTestSupport.initTableInfo(ContentLike.class);
    }

    @BeforeEach
    void injectBaseMapper() {
        // ServiceImpl 的 baseMapper 是继承来的 protected 字段，Mockito 的构造器注入覆盖不到，显式塞进去
        ReflectionTestUtils.setField(service, "baseMapper", contentLikeMapper);
    }

    @Nested
    @DisplayName("点赞：前置查询命中时不该重复改计数")
    class AlreadyLiked {

        @Test
        @DisplayName("已经点过赞 → liked=true，且不再 INSERT、不再改计数")
        void doesNotInsertOrCountAgain() {
            when(contentLikeMapper.selectCount(any())).thenReturn(1L);
            when(contentFeignClient.getLikeCount(CONTENT_ID)).thenReturn(Result.success(43));

            LikeResultVO actual = service.like(CONTENT_ID, USER_ID);

            assertThat(actual.getLiked()).isTrue();
            assertThat(actual.getLikeCount()).isEqualTo(43);
            // 「重复点赞返回 200」的代价就在这里：必须证明没有第二次写
            verify(contentLikeMapper, never()).insert(any());
            verify(contentFeignClient, never()).like(anyLong());
        }
    }

    @Nested
    @DisplayName("点赞：并发窗口内撞唯一索引")
    class ConcurrentDuplicate {

        @Test
        @DisplayName("前置查询说没点过，但 INSERT 撞 1062 → 翻译成成功，不重复改计数")
        void translatesDuplicateKeyToSuccess() {
            when(contentLikeMapper.selectCount(any())).thenReturn(0L);
            when(contentLikeMapper.insert(any()))
                    .thenThrow(new DuplicateKeyException("Duplicate entry for key 'uk_content_user'"));
            when(contentFeignClient.getLikeCount(CONTENT_ID)).thenReturn(Result.success(8));

            LikeResultVO actual = service.like(CONTENT_ID, USER_ID);

            assertThat(actual.getLiked()).isTrue();
            assertThat(actual.getLikeCount()).isEqualTo(8);
            // 关键断言：计数只能被改一次。1062 意味着另一个请求已经加了，
            // 这里再 +1 就双加了。
            verify(contentFeignClient, never()).like(anyLong());
        }

        @Test
        @DisplayName("1062 只吞 DuplicateKeyException，其它异常必须往外抛")
        void doesNotSwallowOtherExceptions() {
            when(contentLikeMapper.selectCount(any())).thenReturn(0L);
            when(contentLikeMapper.insert(any()))
                    .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("连接池耗尽"));

            assertThatThrownBy(() -> service.like(CONTENT_ID, USER_ID))
                    .isInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class);
        }
    }

    @Nested
    @DisplayName("点赞：正常路径")
    class FirstLike {

        @Test
        @DisplayName("首次点赞 → 插入 + 计数 +1，并返回服务端给的最新计数")
        void insertsAndIncrements() {
            when(contentLikeMapper.selectCount(any())).thenReturn(0L);
            when(contentLikeMapper.insert(any())).thenReturn(1);
            when(contentFeignClient.like(CONTENT_ID)).thenReturn(likeSucceeded(1));

            LikeResultVO actual = service.like(CONTENT_ID, USER_ID);

            assertThat(actual.getLiked()).isTrue();
            assertThat(actual.getLikeCount()).isEqualTo(1);
            verify(contentLikeMapper, times(1)).insert(any());
            verify(contentFeignClient, times(1)).like(CONTENT_ID);
        }
    }

    @Nested
    @DisplayName("取消点赞")
    class Unlike {

        @Test
        @DisplayName("点过赞 → 删行 + 计数 -1")
        void deletesAndDecrements() {
            when(contentLikeMapper.delete(any())).thenReturn(1);
            when(contentFeignClient.subLikeCount(CONTENT_ID)).thenReturn(Result.success(42));

            LikeResultVO actual = service.unlike(CONTENT_ID, USER_ID);

            assertThat(actual.getLiked()).isFalse();
            assertThat(actual.getLikeCount()).isEqualTo(42);
            verify(contentFeignClient, times(1)).subLikeCount(CONTENT_ID);
        }

        @Test
        @DisplayName("本来就没点过 → 幂等返回 liked=false，且完全不动计数")
        void noRowNoCountChange() {
            when(contentLikeMapper.delete(any())).thenReturn(0);
            when(contentFeignClient.getLikeCount(CONTENT_ID)).thenReturn(Result.success(42));

            LikeResultVO actual = service.unlike(CONTENT_ID, USER_ID);

            assertThat(actual.getLiked()).isFalse();
            assertThat(actual.getLikeCount()).isEqualTo(42);
            verify(contentFeignClient, never()).subLikeCount(anyLong());
        }
    }

    @Nested
    @DisplayName("我的点赞状态")
    class Status {

        @Test
        @DisplayName("点过 → liked=true")
        void liked() {
            when(contentLikeMapper.selectCount(any())).thenReturn(1L);
            assertThat(service.isLiked(CONTENT_ID, USER_ID)).isTrue();
        }

        @Test
        @DisplayName("没点过 → liked=false")
        void notLiked() {
            when(contentLikeMapper.selectCount(any())).thenReturn(0L);
            assertThat(service.isLiked(CONTENT_ID, USER_ID)).isFalse();
        }
    }

    @Nested
    @DisplayName("批量查已点赞的 contentId（content-service 填详情 liked）")
    class BatchLikedContentIds {

        @Test
        @DisplayName("命中 → 返回 Mapper 给的子集")
        void returnsMapperResult() {
            when(contentLikeMapper.selectLikedContentIds(USER_ID, List.of(300L, 301L)))
                    .thenReturn(List.of(300L));

            assertThat(service.listLikedContentIds(USER_ID, List.of(300L, 301L))).containsExactly(300L);
        }

        @Test
        @DisplayName("空集合 → 不查库，直接空列表（IN () 是语法错误，不是「没命中」）")
        void shortCircuitsOnEmptyInput() {
            assertThat(service.listLikedContentIds(USER_ID, List.of())).isEmpty();

            verify(contentLikeMapper, never()).selectLikedContentIds(anyLong(), anyList());
        }

        @Test
        @DisplayName("userId 为 null → 也不查库（未登录应该在调用方就短路）")
        void shortCircuitsOnNullUser() {
            assertThat(service.listLikedContentIds(null, List.of(300L))).isEmpty();

            verify(contentLikeMapper, never()).selectLikedContentIds(any(), anyList());
        }

        @Test
        @DisplayName("Mapper 返回 null → 归一成空列表，调用方不必判空指针")
        void normalizesNullToEmpty() {
            when(contentLikeMapper.selectLikedContentIds(USER_ID, List.of(300L))).thenReturn(null);

            assertThat(service.listLikedContentIds(USER_ID, List.of(300L))).isEmpty();
        }
    }

    @Nested
    @DisplayName("内容不存在")
    class ContentMissing {

        @Test
        @DisplayName("content-service 说内容不存在 → 抛 2001，不吞")
        void throwsContentNotFound() {
            when(contentLikeMapper.selectCount(any())).thenReturn(0L);
            when(contentLikeMapper.insert(any())).thenReturn(1);
            when(contentFeignClient.like(CONTENT_ID))
                    .thenReturn(Result.fail(ErrorCode.CONTENT_NOT_FOUND));

            assertThatThrownBy(() -> service.like(CONTENT_ID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode())
                    .isEqualTo(ErrorCode.CONTENT_NOT_FOUND.getCode());
        }
    }
}