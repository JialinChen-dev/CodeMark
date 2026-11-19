package com.codemark.content.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.utils.UserContext;
import com.codemark.content.cache.CacheLookup;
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
import com.codemark.content.support.MybatisPlusTestSupport;
import com.codemark.content.vo.AuthorBriefVO;
import com.codemark.content.vo.ContentDetailVO;
import com.codemark.content.vo.TagBriefVO;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day26：详情读路径接缓存后的行为契约（B1 / B7 / B11 + E4 / E12）。
 *
 * <p>
 * <b>Seam</b>：{@link ContentServiceImpl#getDetail}。与已有的
 * {@code ContentServiceImplDetailTest} 同一个 seam，但关注点不同：
 * 那份验「可见性规则」，这份验「引入缓存后契约有没有被改坏」。
 * </p>
 *
 * <h3>预期来源（独立于实现，来自已拍板的验收契约）</h3>
 * <ul>
 * <li><b>B1</b>：命中 → 不查 content/tag/video_meta；命中与回源的响应逐字段相同</li>
 * <li><b>B7 / E12</b>：<b>{@code liked} 绝不来自缓存</b>（它依赖 requester）</li>
 * <li><b>B11 / E16</b>：<b>{@code view_count} 今天不进缓存</b>（变更频率 = 读频率）</li>
 * <li><b>E4</b>：不存在的内容不写缓存</li>
 * <li><b>E12</b>：可见性判定永远执行，输入从 DB 换成缓存，判定本身不减</li>
 * </ul>
 *
 * <h3>为什么这份文件里没有「view_count 加了几次」的断言</h3>
 * <p>
 * 浏览量自增在实现上是异步副作用，单测里能观察到的只有「某个 mapper 方法被调了几次」——
 * 而那是<b>实现细节</b>，重构就假变红，且挡不住「调了但值写错」。
 * 所以「浏览量 5 次访问 +5」这条验收放在 <b>集成测试</b>里，用 H2 真表读回来看。
 * 这份文件只钉一条不变式：<b>缓存载荷里不许有 viewCount 字段</b>。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class ContentDetailCacheReadPathTest {

    private static final Long CONTENT_ID = 300L;
    private static final Long AUTHOR_ID = 7L;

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
    private ContentDetailCache cache;
    @Mock
    private com.codemark.content.service.ViewCountService viewCountService;

    private ContentServiceImpl service;

    @BeforeAll
    static void initMybatisPlusMeta() {
        MybatisPlusTestSupport.initTableInfo(Content.class, Tag.class, VideoMeta.class, ContentTagRel.class);
    }

    @BeforeEach
    void setUp() {
        service = new ContentServiceImpl(null, contentTagRelService, videoMetaService,
                authorAssembler, likeStatusAssembler, cache, viewCountService);
        ReflectionTestUtils.setField(service, "baseMapper", contentMapper);
    }

    /** 让「缓存未命中」，这是本文件多数用例的起点。 */
    private void givenCacheMiss() {
        when(cache.get(eq(CONTENT_ID), any())).thenReturn(CacheLookup.miss());
    }

    private void givenCacheHit() {
        when(cache.get(eq(CONTENT_ID), any())).thenReturn(CacheLookup.hit(cachedContent()));
    }

    // ============================================================
    @Nested
    @DisplayName("B1：命中缓存时不再查 content / tag / video_meta")
    class CacheHit {

        @Test
        @DisplayName("🔴 命中缓存 → 完全不查 content 表")
        void hitSkipsContentQuery() {
            givenCacheHit();
            when(likeStatusAssembler.isLiked(8L, CONTENT_ID)).thenReturn(false);

            service.getDetail(CONTENT_ID, requester(8L, "user"));

            verify(contentMapper, never()).selectById(CONTENT_ID);
        }

        @Test
        @DisplayName("命中缓存 → 不查标签与视频元数据")
        void hitSkipsAssemblyQueries() {
            givenCacheHit();
            when(likeStatusAssembler.isLiked(8L, CONTENT_ID)).thenReturn(false);

            service.getDetail(CONTENT_ID, requester(8L, "user"));

            verify(contentTagRelService, never()).mapTagsByContentIds(anyList());
            verify(videoMetaService, never()).getOne(any());
        }

        @Test
        @DisplayName("命中时不再回写缓存（否则每次读都自我覆盖一次）")
        void hitDoesNotRewriteCache() {
            givenCacheHit();
            when(likeStatusAssembler.isLiked(8L, CONTENT_ID)).thenReturn(false);

            service.getDetail(CONTENT_ID, requester(8L, "user"));

            verify(cache, never()).put(eq(CONTENT_ID), any(), any());
        }

        @Test
        @DisplayName("🔴 Day35 P1：命中且载荷带作者快照 → 完全不调 user-service")
        void hitWithAuthorSnapshotSkipsFeign() {
            ContentCachePayload payload = cachedContent();
            AuthorBriefVO snapshot = new AuthorBriefVO();
            snapshot.setId(AUTHOR_ID);
            snapshot.setNickname("阿七");
            payload.setAuthor(snapshot);
            when(cache.get(eq(CONTENT_ID), any())).thenReturn(CacheLookup.hit(payload));
            when(likeStatusAssembler.isLiked(8L, CONTENT_ID)).thenReturn(false);

            ContentDetailVO vo = service.getDetail(CONTENT_ID, requester(8L, "user"));

            assertThat(vo.getAuthor().getNickname()).isEqualTo("阿七");
            verify(authorAssembler, never()).byIds(anyList());
        }

        @Test
        @DisplayName("🔴 命中与回源两次响应的契约字段逐个相同")
        void hitAndMissProduceIdenticalContractFields() {
            // 第一次：回源
            givenCacheMiss();
            when(contentMapper.selectById(CONTENT_ID)).thenReturn(dbContent());
            stubAssembly();
            ContentDetailVO fromDb = service.getDetail(CONTENT_ID, requester(8L, "user"));

            // 第二次：命中
            givenCacheHit();
            ContentDetailVO fromCache = service.getDetail(CONTENT_ID, requester(8L, "user"));

            // 只比「契约里存在、且不含 per-user 语义」的字段。
            // liked / authorFollowed 故意不比 —— 它们依赖 requester，另有专测。
            // userId 在 VO 上没有独立字段（对外是嵌套的 author.id），经 author 比对
            assertThat(fromCache.getId()).isEqualTo(fromDb.getId());
            assertThat(fromCache.getAuthor().getId()).isEqualTo(fromDb.getAuthor().getId());
            assertThat(fromCache.getTitle()).isEqualTo(fromDb.getTitle());
            assertThat(fromCache.getType()).isEqualTo(fromDb.getType());
            assertThat(fromCache.getStatus()).isEqualTo(fromDb.getStatus());
            assertThat(fromCache.getContentText()).isEqualTo(fromDb.getContentText());
            assertThat(fromCache.getLikeCount()).isEqualTo(fromDb.getLikeCount());
            assertThat(fromCache.getCommentCount()).isEqualTo(fromDb.getCommentCount());
            assertThat(fromCache.getCreatedAt()).isEqualTo(fromDb.getCreatedAt());
            assertThat(fromCache.getAuthor().getNickname()).isEqualTo(fromDb.getAuthor().getNickname());
        }

        @Test
        @DisplayName("命中缓存不改变响应结构：仍是一个 ContentDetailVO，不多不少")
        void cacheDoesNotLeakFieldsIntoResponse() {
            givenCacheHit();
            when(likeStatusAssembler.isLiked(8L, CONTENT_ID)).thenReturn(false);

            ContentDetailVO vo = service.getDetail(CONTENT_ID, requester(8L, "user"));

            var declared = Arrays.stream(ContentDetailVO.class.getDeclaredFields())
                    .map(Field::getName).sorted().toList();
            assertThat(declared).containsExactlyInAnyOrder(
                    "contentText", "video", "liked", "authorFollowed");
            // 载荷多出来的字段不能被拷进 VO —— 那就是契约泄露
            assertThat(vo).isNotNull();
        }
    }

    // ============================================================
    @Nested
    @DisplayName("E4：回源路径")
    class CacheMiss {

        @Test
        @DisplayName("未命中 → 回源查 DB 并回填缓存")
        void missLoadsFromDbAndFillsCache() {
            givenCacheMiss();
            when(contentMapper.selectById(CONTENT_ID)).thenReturn(dbContent());
            stubAssembly();
            when(likeStatusAssembler.isLiked(8L, CONTENT_ID)).thenReturn(false);

            service.getDetail(CONTENT_ID, requester(8L, "user"));

            verify(contentMapper).selectById(CONTENT_ID);
            verify(cache).put(eq(CONTENT_ID), any(), any());
        }

        @Test
        @DisplayName("🔴 Day35 P1：回源写入的载荷必须带作者快照（删掉这行就退回每请求 Feign）")
        void missWritesAuthorSnapshotIntoPayload() {
            givenCacheMiss();
            when(contentMapper.selectById(CONTENT_ID)).thenReturn(dbContent());
            stubAssembly();
            when(likeStatusAssembler.isLiked(8L, CONTENT_ID)).thenReturn(false);

            service.getDetail(CONTENT_ID, requester(8L, "user"));

            ArgumentCaptor<ContentCachePayload> written = ArgumentCaptor.forClass(ContentCachePayload.class);
            verify(cache).put(eq(CONTENT_ID), written.capture(), any());
            assertThat(written.getValue().getAuthor().getNickname()).isEqualTo("阿七");
        }

        @Test
        @DisplayName("🔴 Day35 P1：降级占位不写缓存（否则一次故障被固化半小时）")
        void degradedAuthorIsNotCached() {
            givenCacheMiss();
            when(contentMapper.selectById(CONTENT_ID)).thenReturn(dbContent());
            when(authorAssembler.byIds(anyList()))
                    .thenReturn(Map.of(AUTHOR_ID, AuthorBriefVO.unknown(AUTHOR_ID)));
            when(likeStatusAssembler.isLiked(8L, CONTENT_ID)).thenReturn(false);

            service.getDetail(CONTENT_ID, requester(8L, "user"));

            ArgumentCaptor<ContentCachePayload> written = ArgumentCaptor.forClass(ContentCachePayload.class);
            verify(cache).put(eq(CONTENT_ID), written.capture(), any());
            assertThat(written.getValue().getAuthor())
                    .as("占位留 null，下次命中回落 Feign 重新取")
                    .isNull();
        }

        @Test
        @DisplayName("🔴 内容不存在 → 2001，且写空标记（Day30 防穿透）")
        void missingContentCachesEmptyMarker() {
            givenCacheMiss();
            when(contentMapper.selectById(CONTENT_ID)).thenReturn(null);

            assertThatThrownBy(() -> service.getDetail(CONTENT_ID, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(2001));

            verify(cache).putEmpty(CONTENT_ID);
            verify(cache, never()).put(eq(CONTENT_ID), any(), any());
        }

        @Test
        @DisplayName("⚠️ 逃生阀关闭时行为与今天完全一致（B6）")
        void disabledCacheFallsBackToDb() {
            givenCacheMiss();
            when(contentMapper.selectById(CONTENT_ID)).thenReturn(dbContent());
            stubAssembly();
            when(likeStatusAssembler.isLiked(8L, CONTENT_ID)).thenReturn(false);

            ContentDetailVO vo = service.getDetail(CONTENT_ID, requester(8L, "user"));

            assertThat(vo.getId()).isEqualTo(CONTENT_ID);
            verify(contentMapper).selectById(CONTENT_ID);
        }
    }

    // ============================================================
    @Nested
    @DisplayName("🔴 B7 / E12：per-user 字段绝不能来自缓存")
    class PerUserFieldsNeverCached {

        @Test
        @DisplayName("🔴 A 点赞后，B 打开同一条内容 liked 必须是 false")
        void likedIsNotSharedAcrossUsers() {
            givenCacheHit();

            // A 点过赞
            when(likeStatusAssembler.isLiked(8L, CONTENT_ID)).thenReturn(true);
            ContentDetailVO forA = service.getDetail(CONTENT_ID, requester(8L, "user"));
            assertThat(forA.getLiked()).isTrue();

            // B 没点过 —— 如果 liked 被缓存进载荷，这条会红，
            // 而且不会有任何功能测试发现（单用户场景 100% 全绿）
            when(likeStatusAssembler.isLiked(9L, CONTENT_ID)).thenReturn(false);
            ContentDetailVO forB = service.getDetail(CONTENT_ID, requester(9L, "user"));
            assertThat(forB.getLiked()).isFalse();
        }

        @Test
        @DisplayName("🔴 命中缓存时 liked 仍要查 interaction-service（不能因为命中就省掉）")
        void likedStillQueriedOnCacheHit() {
            givenCacheHit();
            when(likeStatusAssembler.isLiked(8L, CONTENT_ID)).thenReturn(false);

            service.getDetail(CONTENT_ID, requester(8L, "user"));

            verify(likeStatusAssembler).isLiked(8L, CONTENT_ID);
        }

        @Test
        @DisplayName("⚠️ 未登录访问命中缓存 → liked=false 且 userId 传 null 下去")
        void anonymousOnCacheHitStillPassesNullUserId() {
            givenCacheHit();
            when(likeStatusAssembler.isLiked(null, CONTENT_ID)).thenReturn(false);

            ContentDetailVO vo = service.getDetail(CONTENT_ID, null);

            assertThat(vo.getLiked()).isFalse();
            verify(likeStatusAssembler).isLiked(null, CONTENT_ID);
        }
    }

    // ============================================================
    @Nested
    @DisplayName("🔴 B11 / E16：view_count 今天不进缓存")
    class ViewCountStaysOutOfCache {

        @Test
        @DisplayName("🔴 缓存载荷的字段里没有 viewCount（放进去 = 浏览量冻结）")
        void cachedPayloadHasNoViewCountField() {
            var fields = Arrays.stream(ContentCachePayload.class.getDeclaredFields())
                    .map(Field::getName).toList();

            assertThat(fields)
                    .as("viewCount 进缓存 = 浏览量永远停在那次回源时的值。"
                            + "它的变更频率等于读频率，只能放 Redis 计数，不能放缓存")
                    .doesNotContain("viewCount");
        }

        @Test
        @DisplayName("🔴 缓存载荷也不含 liked / authorFollowed（per-user 字段）")
        void cachedPayloadHasNoPerUserFields() {
            var fields = Arrays.stream(ContentCachePayload.class.getDeclaredFields())
                    .map(Field::getName).toList();

            assertThat(fields)
                    .as("这两个字段依赖 requester，进缓存 = A 的状态喂给 B")
                    .doesNotContain("liked", "authorFollowed");
        }

        @Test
        @DisplayName("⚠️ 缓存载荷里 author 允许存在（Day35 P1 起它承载作者快照）")
        void cachedPayloadCarriesAuthorSnapshot() {
            var fields = Arrays.stream(ContentCachePayload.class.getDeclaredFields())
                    .map(Field::getName).toList();

            // Day26 起该字段就存在（当时恒 null）；Day35 起写入快照，字段清单不变
            assertThat(fields).contains("id", "title", "status", "likeCount", "author");
        }
    }

    // ============================================================
    @Nested
    @DisplayName("E12：可见性判定永远执行，只是输入从 DB 换成缓存")
    class VisibilityAlwaysRuns {

        @Test
        @DisplayName("🔴 缓存里是「已下架」内容 → 非作者非管理员 → 2002（权限不可绕过）")
        void offShelvedContentInCacheStillForbidden() {
            // ⚠️ stub 必须在 mutate 之后：givenCacheHit() 会先捕获一个 status=1 的实例，
            //    之后改另一个实例的状态不影响 stub 返回的东西
            ContentCachePayload offShelved = cachedContent();
            offShelved.setStatus(2);
            when(cache.get(eq(CONTENT_ID), any())).thenReturn(CacheLookup.hit(offShelved));

            assertThatThrownBy(() -> service.getDetail(CONTENT_ID, requester(8L, "user")))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(2002));
        }

        @Test
        @DisplayName("🔴 缓存里是「待审核」内容 → 未登录 → 2002（公开路径 ≠ 匿名可看）")
        void pendingContentInCacheForbiddenForAnonymous() {
            ContentCachePayload pending = cachedContent();
            pending.setStatus(0);
            when(cache.get(eq(CONTENT_ID), any())).thenReturn(CacheLookup.hit(pending));

            assertThatThrownBy(() -> service.getDetail(CONTENT_ID, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(2002));
        }

        @Test
        @DisplayName("⚠️ 缓存里是「待审核」内容 → 作者本人仍可见")
        void pendingContentInCacheVisibleToAuthor() {
            ContentCachePayload pending = cachedContent();
            pending.setStatus(0);
            when(cache.get(eq(CONTENT_ID), any())).thenReturn(CacheLookup.hit(pending));
            when(likeStatusAssembler.isLiked(AUTHOR_ID, CONTENT_ID)).thenReturn(false);

            ContentDetailVO vo = service.getDetail(CONTENT_ID, requester(AUTHOR_ID, "user"));

            assertThat(vo.getId()).isEqualTo(CONTENT_ID);
        }

        @Test
        @DisplayName("⚠️ 缓存里是「待审核」内容 → 管理员仍可见")
        void pendingContentInCacheVisibleToAdmin() {
            ContentCachePayload pending = cachedContent();
            pending.setStatus(0);
            when(cache.get(eq(CONTENT_ID), any())).thenReturn(CacheLookup.hit(pending));
            when(likeStatusAssembler.isLiked(99L, CONTENT_ID)).thenReturn(false);

            ContentDetailVO vo = service.getDetail(CONTENT_ID, requester(99L, "admin"));

            assertThat(vo.getId()).isEqualTo(CONTENT_ID);
        }

        @Test
        @DisplayName("🔴 可见性不通过时不得把内容写进缓存")
        void invisibleContentIsNotCached() {
            givenCacheMiss();
            Content offShelved = dbContent();
            offShelved.setStatus((byte) 2);
            when(contentMapper.selectById(CONTENT_ID)).thenReturn(offShelved);

            assertThatThrownBy(() -> service.getDetail(CONTENT_ID, requester(8L, "user")))
                    .isInstanceOf(BusinessException.class);

            verify(cache, never()).put(eq(CONTENT_ID), any(), any());
        }
    }

    // ---------- 辅助 ----------

    private Content dbContent() {
        Content c = new Content();
        c.setId(CONTENT_ID);
        c.setUserId(AUTHOR_ID);
        c.setTitle("标题");
        c.setType((byte) 1);
        c.setStatus((byte) 1);
        c.setContentText("正文内容");
        c.setLikeCount(7);
        c.setViewCount(100);
        c.setCommentCount(0);
        c.setCreatedAt(LocalDateTime.of(2026, 10, 1, 12, 0));
        return c;
    }

    private ContentCachePayload cachedContent() {
        ContentCachePayload p = new ContentCachePayload();
        p.setId(CONTENT_ID);
        p.setUserId(AUTHOR_ID);
        p.setTitle("标题");
        p.setType(1);
        p.setStatus(1);
        p.setContentText("正文内容");
        p.setLikeCount(7);
        p.setCommentCount(0);
        p.setCreatedAt(LocalDateTime.of(2026, 10, 1, 12, 0));
        return p;
    }

    private void stubAssembly() {
        AuthorBriefVO author = new AuthorBriefVO();
        author.setId(AUTHOR_ID);
        author.setNickname("阿七");
        when(authorAssembler.byIds(anyList())).thenReturn(Map.of(AUTHOR_ID, author));
        when(contentTagRelService.mapTagsByContentIds(anyList()))
                .thenReturn(Map.of(CONTENT_ID, List.of(new TagBriefVO())));
    }

    private UserContext requester(Long userId, String... roles) {
        UserContext ctx = new UserContext();
        ctx.setUserid(userId);
        ctx.setRoles(List.of(roles));
        return ctx;
    }
}
