package com.codemark.content.service.impl;

import com.codemark.common.config.CacheProperties;
import com.codemark.common.config.RedisConfig;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.utils.UserContext;
import com.codemark.content.cache.ContentCachePayload;
import com.codemark.content.cache.ContentDetailCache;
import com.codemark.content.entity.Content;
import com.codemark.content.entity.ContentTagRel;
import com.codemark.content.entity.Tag;
import com.codemark.content.entity.VideoMeta;
import com.codemark.content.mapper.ContentMapper;
import com.codemark.content.service.AuthorAssembler;
import com.codemark.content.service.ContentTagRelService;
import com.codemark.content.service.LikeStatusAssembler;
import com.codemark.content.service.VideoMetaService;
import com.codemark.content.service.ViewCountService;
import com.codemark.content.support.MybatisPlusTestSupport;
import com.codemark.content.vo.AuthorBriefVO;
import com.codemark.content.vo.ContentDetailVO;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day30 第一阶段：详情空值缓存（防穿透）的行为契约。
 * Seam = {@link ContentServiceImpl#getDetail} + 真实 {@link ContentDetailCache}；
 * 不引用尚未实现的 {@code CacheLookup}/{@code putEmpty}，实现前后都能编译。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ContentEmptyValueCacheTest {

    private static final Long CONTENT_ID = 300L;
    private static final Long AUTHOR_ID = 7L;
    private static final Long MISSING_ID = 999999L;
    private static final String MISSING_KEY = "codemark:content:detail:" + MISSING_ID;
    private static final Duration EMPTY_TTL = Duration.ofSeconds(300);
    private static final ObjectMapper JSON = RedisConfig.buildCacheObjectMapper();

    @Mock
    private ContentMapper contentMapper;
    @Mock
    private ContentTagRelService contentTagRelService;
    @Mock
    private VideoMetaService videoMetaService;
    @Mock
    private AuthorAssembler authorAssembler;
    @Mock
    private LikeStatusAssembler likeStatusAssembler;
    @Mock
    private StringRedisTemplate redis;
    @Mock
    private ValueOperations<String, String> valueOps;
    @Mock
    private ViewCountService viewCountService;

    private Map<String, String> redisStore;
    private CacheProperties props;
    private Cache<String, ContentCachePayload> localCache;
    private ContentServiceImpl service;

    @BeforeAll
    static void initMybatisPlusMeta() {
        MybatisPlusTestSupport.initTableInfo(Content.class, Tag.class, VideoMeta.class, ContentTagRel.class);
    }

    @BeforeEach
    void setUp() {
        redisStore = new ConcurrentHashMap<>();
        props = new CacheProperties();
        localCache = Caffeine.newBuilder()
                .maximumSize(1000)
                .expireAfterWrite(Duration.ofSeconds(30))
                .recordStats()
                .build();
        ContentDetailCache detailCache = new ContentDetailCache(redis, JSON, props, localCache);
        service = new ContentServiceImpl(null, contentTagRelService, videoMetaService,
                authorAssembler, likeStatusAssembler, detailCache, viewCountService);
        ReflectionTestUtils.setField(service, "baseMapper", contentMapper);

        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenAnswer(inv -> redisStore.get(inv.getArgument(0)));
        doAnswer(inv -> {
            redisStore.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
    }

    // ============================================================
    @Test
    @DisplayName("🔴 首次 404 → 2001，空标记只写 Redis（TTL 300s），不占 L1")
    void firstMissingDetailWritesEmptyMarkerToRedisOnly() throws Exception {
        when(contentMapper.selectById(MISSING_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.getDetail(MISSING_ID, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(2001));

        var json = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(eq(MISSING_KEY), json.capture(), eq(EMPTY_TTL));

        JsonNode marker = JSON.readTree(json.getValue());
        assertThat(marker.path("__empty").asBoolean())
                .as("空标记必须由 __empty 字段表达；字段名写错时读路径会把它当正常载荷")
                .isTrue();
        assertThat(localCache.getIfPresent(MISSING_KEY))
                .as("空标记只写 L2：放进 L1 会挤占 1000 个容量坑位，反而制造回源")
                .isNull();
    }

    @Test
    @DisplayName("🔴 空值 TTL 内第二次 404 → 仍 2001，且 content 表只查 1 次")
    void secondMissingDetailDoesNotHitDatabase() {
        when(contentMapper.selectById(MISSING_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.getDetail(MISSING_ID, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(2001));
        assertThatThrownBy(() -> service.getDetail(MISSING_ID, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(2001));

        verify(contentMapper, times(1)).selectById(MISSING_ID);
        verify(valueOps, times(1)).set(eq(MISSING_KEY), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("🔴 Redis 已有空标记 → 直接 2001，0 次 DB、0 次重写")
    void preloadedEmptyMarkerShortCircuitsWithoutDatabase() {
        redisStore.put(MISSING_KEY, "{\"__empty\":true}");

        assertThatThrownBy(() -> service.getDetail(MISSING_ID, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(2001));

        verify(contentMapper, never()).selectById(MISSING_ID);
        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("🔴 2002（存在但无权限）绝不缓存空值；作者随后仍能查到")
    void forbiddenContentIsNeverCachedAsEmpty() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(dbContent((byte) 0));
        stubAuthorAssembly();

        assertThatThrownBy(() -> service.getDetail(CONTENT_ID, requester(8L)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(2002));

        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));

        ContentDetailVO forAuthor = service.getDetail(CONTENT_ID, requester(AUTHOR_ID));
        assertThat(forAuthor.getId())
                .as("若 2002 被缓存成空值，作者会被自己的缓存挡在门外，返回 2001")
                .isEqualTo(CONTENT_ID);
        verify(contentMapper, times(2)).selectById(CONTENT_ID);
    }

    @Test
    @DisplayName("🔴 非法 id（null / 0 / 负数）→ 2001，且不读缓存、不写缓存、不查 DB")
    void invalidIdSkipsCacheAndDatabase() {
        for (Long id : new Long[]{null, 0L, -1L}) {
            assertThatThrownBy(() -> service.getDetail(id, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(2001));
        }

        verify(contentMapper, never()).selectById(any());
        verify(valueOps, never()).get(anyString());
        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("🔴 null-cache-enabled=false → 退回 Day26：不写空值，每次仍回源")
    void disabledNullCacheFallsBackToDatabaseEveryTime() {
        setCacheProperty(props, "nullCacheEnabled", false);
        when(contentMapper.selectById(MISSING_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.getDetail(MISSING_ID, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(2001));
        assertThatThrownBy(() -> service.getDetail(MISSING_ID, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(2001));

        verify(contentMapper, times(2)).selectById(MISSING_ID);
        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("🔴 Redis 写空标记失败 → 仍返回 2001，不把异常抛给调用方")
    void redisWriteFailureStillReturnsNotFound() {
        when(contentMapper.selectById(MISSING_ID)).thenReturn(null);
        doThrow(new RuntimeException("redis down"))
                .when(valueOps).set(anyString(), anyString(), any(Duration.class));

        assertThatThrownBy(() -> service.getDetail(MISSING_ID, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(2001));

        verify(valueOps).set(eq(MISSING_KEY), anyString(), any(Duration.class));
    }

    // ---------- 辅助 ----------

    private Content dbContent(byte status) {
        Content c = new Content();
        c.setId(CONTENT_ID);
        c.setUserId(AUTHOR_ID);
        c.setTitle("标题");
        c.setType((byte) 1);
        c.setStatus(status);
        c.setContentText("正文内容");
        c.setLikeCount(7);
        c.setViewCount(100);
        c.setCommentCount(0);
        c.setCreatedAt(LocalDateTime.of(2026, 10, 1, 12, 0));
        return c;
    }

    private void stubAuthorAssembly() {
        AuthorBriefVO author = new AuthorBriefVO();
        author.setId(AUTHOR_ID);
        author.setNickname("作者");
        when(authorAssembler.byIds(anyList())).thenReturn(Map.of(AUTHOR_ID, author));
        when(contentTagRelService.mapTagsByContentIds(anyList()))
                .thenReturn(Map.<Long, List<com.codemark.content.vo.TagBriefVO>>of(CONTENT_ID, List.of()));
        when(viewCountService.incrementAndGet(eq(CONTENT_ID), any())).thenReturn(101);
        when(likeStatusAssembler.isLiked(any(), eq(CONTENT_ID))).thenReturn(false);
    }

    private UserContext requester(Long userId, String... roles) {
        UserContext ctx = new UserContext();
        ctx.setUserid(userId);
        ctx.setRoles(List.of(roles));
        return ctx;
    }

    /**
     * 通过反射写新配置字段：字段尚不存在时直接让测试失败，
     * 而不是静默跳过（否则“开关没生效”会被误判为通过）。
     */
    private static void setCacheProperty(CacheProperties target, String fieldName, Object value) {
        try {
            Field field = CacheProperties.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (NoSuchFieldException e) {
            throw new AssertionError("CacheProperties 缺少字段 " + fieldName
                    + "（Day30 T2 未实现，空值开关无法验证）", e);
        } catch (IllegalAccessException e) {
            throw new AssertionError("无法写入 CacheProperties." + fieldName, e);
        }
    }
}
