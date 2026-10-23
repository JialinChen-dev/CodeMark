package com.codemark.content.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.utils.UserContext;
import com.codemark.content.cache.CacheLookup;
import com.codemark.content.entity.Content;
import com.codemark.content.entity.ContentTagRel;
import com.codemark.content.entity.Tag;
import com.codemark.content.entity.VideoMeta;
import com.codemark.content.mapper.ContentMapper;
import com.codemark.content.service.ContentTagRelService;
import com.codemark.content.service.LikeStatusAssembler;
import com.codemark.content.service.VideoMetaService;
import com.codemark.content.service.AuthorAssembler;
import com.codemark.content.support.MybatisPlusTestSupport;
import com.codemark.content.vo.AuthorBriefVO;
import com.codemark.content.vo.ContentDetailVO;
import com.codemark.content.vo.TagBriefVO;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 详情接口（契约 api.md 2.3 + Day13 决策 6）的业务分支单测。
 *
 * <p>Seam：ContentService.getDetail。验的是卫语句顺序（2001 → 2002）、
 * 可见性规则（公开 / 作者本人 / 管理员 / 其他人都看什么）、字段裁剪
 * （video 仅 type=2、liked/authorFollowed 的降级位）。</p>
 *
 * <p>「20 并发 +20」的原子性不在这里验 —— Mockito 世界没有真数据库，
 * 由 H2 集成测试（ContentQueryIntegrationTest）负责。</p>
 */
@ExtendWith(MockitoExtension.class)
class ContentServiceImplDetailTest {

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
    private com.codemark.content.cache.ContentDetailCache detailCache;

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
                authorAssembler, likeStatusAssembler, detailCache, viewCountService);
        ReflectionTestUtils.setField(service, "baseMapper", contentMapper);
        // 这些用例只验业务分支，默认让缓存 miss，走 DB 路径
        lenient().when(detailCache.get(any(), any())).thenReturn(CacheLookup.miss());
    }

    private Content content(int status, int type) {
        Content c = new Content();
        c.setId(CONTENT_ID);
        c.setUserId(AUTHOR_ID);
        c.setTitle("标题");
        c.setType((byte) type);
        c.setStatus((byte) status);
        c.setContentText("正文内容");
        return c;
    }

    private UserContext requester(Long userId, String... roles) {
        UserContext ctx = new UserContext();
        ctx.setUserid(userId);
        ctx.setRoles(List.of(roles));
        return ctx;
    }

    private void stubAssembly() {
        AuthorBriefVO author = new AuthorBriefVO();
        author.setId(AUTHOR_ID);
        author.setNickname("阿七");
        when(authorAssembler.byIds(anyList())).thenReturn(Map.of(AUTHOR_ID, author));
        when(contentTagRelService.mapTagsByContentIds(anyList()))
                .thenReturn(Map.of(CONTENT_ID, List.of(new TagBriefVO())));
    }

    @Test
    @DisplayName("内容不存在 → 2001，且发生在可见性判断之前（先存在后可见）")
    void throwsNotFoundForMissingContent() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.getDetail(CONTENT_ID, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(2001));
    }

    @Test
    @DisplayName("待审核内容：未登录 → 2002（公开路径身份可选，未登录必然非作者）")
    void forbidsAnonymousOnPendingContent() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(0, 1));

        assertThatThrownBy(() -> service.getDetail(CONTENT_ID, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(2002));
    }

    @Test
    @DisplayName("待审核内容：登录的其他用户 → 2002")
    void forbidsOtherUserOnPendingContent() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(0, 1));

        assertThatThrownBy(() -> service.getDetail(CONTENT_ID, requester(8L, "user")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(2002));
    }

    @Test
    @DisplayName("待审核内容：作者本人可见，liked/authorFollowed 是显式降级位 false")
    void allowsAuthorOnPendingContent() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(0, 1));
        stubAssembly();

        ContentDetailVO vo = service.getDetail(CONTENT_ID, requester(AUTHOR_ID, "user"));

        assertThat(vo.getId()).isEqualTo(CONTENT_ID);
        assertThat(vo.getContentText()).isEqualTo("正文内容");
        assertThat(vo.getLiked()).isFalse();
        assertThat(vo.getAuthorFollowed()).isFalse();
        assertThat(vo.getAuthor().getNickname()).isEqualTo("阿七");
    }

    @Test
    @DisplayName("待审核内容：管理员放行（token 角色提示值，MVP 口径）")
    void allowsAdminOnPendingContent() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(0, 1));
        stubAssembly();

        ContentDetailVO vo = service.getDetail(CONTENT_ID, requester(9L, "admin"));

        assertThat(vo.getId()).isEqualTo(CONTENT_ID);
    }

    @Test
    @DisplayName("已发布内容：未登录可见")
    void allowsAnonymousOnPublishedContent() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(1, 1));
        stubAssembly();

        ContentDetailVO vo = service.getDetail(CONTENT_ID, null);

        assertThat(vo.getId()).isEqualTo(CONTENT_ID);
    }

    @Test
    @DisplayName("type=1 图文：video 为 null，且不查 video_meta")
    void skipsVideoForArticle() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(1, 1));
        stubAssembly();

        ContentDetailVO vo = service.getDetail(CONTENT_ID, null);

        assertThat(vo.getVideo()).isNull();
        verifyNoInteractions(videoMetaService);
    }

    @Test
    @DisplayName("type=2 视频：组装 video 对象（videoUrl/duration/resolution/fileSize）")
    void assemblesVideoForVideoType() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(1, 2));
        stubAssembly();
        VideoMeta meta = new VideoMeta();
        meta.setContentId(CONTENT_ID);
        meta.setVideoUrl("/media/video/a.mp4");
        meta.setDuration(180);
        meta.setResolution("1080p");
        meta.setFileSize(1_048_576L);
        when(videoMetaService.getOne(any())).thenReturn(meta);

        ContentDetailVO vo = service.getDetail(CONTENT_ID, null);

        assertThat(vo.getVideo()).isNotNull();
        assertThat(vo.getVideo().getVideoUrl()).isEqualTo("/media/video/a.mp4");
        assertThat(vo.getVideo().getDuration()).isEqualTo(180);
        assertThat(vo.getVideo().getResolution()).isEqualTo("1080p");
        assertThat(vo.getVideo().getFileSize()).isEqualTo(1_048_576);
    }

    @Test
    @DisplayName("liked 来自 interaction 查询，不再是写死的 false（回归：离开详情再回来要高亮）")
    void resolvesLikedFromAssembler() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(1, 1));
        stubAssembly();
        when(likeStatusAssembler.isLiked(8L, CONTENT_ID)).thenReturn(true);

        ContentDetailVO vo = service.getDetail(CONTENT_ID, requester(8L, "user"));

        // 这条断言就是本次改动的全部意义：以前这里恒为 false
        assertThat(vo.getLiked()).isTrue();
    }

    @Test
    @DisplayName("未登录 → liked=false 且 userId 传 null 下去（前端据此跳登录）")
    void passesNullUserIdForAnonymous() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(1, 1));
        stubAssembly();
        when(likeStatusAssembler.isLiked(null, CONTENT_ID)).thenReturn(false);

        ContentDetailVO vo = service.getDetail(CONTENT_ID, null);

        assertThat(vo.getLiked()).isFalse();
        verify(likeStatusAssembler).isLiked(null, CONTENT_ID);
    }
}
