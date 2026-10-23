package com.codemark.content.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.content.dto.ContentCreateDTO;
import com.codemark.content.entity.Content;
import com.codemark.content.entity.ContentTagRel;
import com.codemark.content.entity.Tag;
import com.codemark.content.entity.VideoMeta;
import com.codemark.content.mapper.ContentMapper;
import com.codemark.content.mapper.TagMapper;
import com.codemark.content.service.ContentTagRelService;
import com.codemark.content.service.VideoMetaService;
import com.codemark.content.support.MybatisPlusTestSupport;
import com.codemark.content.vo.ContentPublishVO;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 发布接口的单元测试（契约 api.md 2.5 + Day12 六个设计决策的行为规格）。
 *
 * <p>测试的是 Service 的业务分支，不起容器、不连库 —— 快，改实现不break。
 * 「事务真的在滚」这条最硬的红线不在这里验：Mockito 世界里没有真事务，
 * 由 H2 集成测试（{@code ContentPublishRollbackTest}）负责。</p>
 */
@ExtendWith(MockitoExtension.class)
class ContentServiceImplPublishTest {

    @Mock
    private ContentMapper contentMapper;

    @Mock
    private TagMapper tagMapper;

    @Mock
    private ContentTagRelService contentTagRelService;

    @Mock
    private VideoMetaService videoMetaService;

    @Mock
    private com.codemark.content.service.AuthorAssembler authorAssembler;

    @Mock
    private com.codemark.content.service.LikeStatusAssembler likeStatusAssembler;

    @Mock
    private com.codemark.content.cache.ContentDetailCache detailCache;

    @Mock
    private com.codemark.content.service.ViewCountService viewCountService;

    @Captor
    private ArgumentCaptor<List<Long>> tagListCaptor;

    private ContentServiceImpl service;

    @BeforeAll
    static void initMybatisPlusMeta() {
        MybatisPlusTestSupport.initTableInfo(Content.class, Tag.class, VideoMeta.class, ContentTagRel.class);
    }

    @BeforeEach
    void setUp() {
        service = new ContentServiceImpl(tagMapper, contentTagRelService, videoMetaService,
                authorAssembler, likeStatusAssembler, detailCache, viewCountService);
        ReflectionTestUtils.setField(service, "baseMapper", contentMapper);
    }

    private ContentCreateDTO dto(int type, String title, List<Long> tagIds) {
        ContentCreateDTO d = new ContentCreateDTO();
        d.setTitle(title);
        d.setType(type);
        d.setTagIds(tagIds);
        return d;
    }

    @Test
    @DisplayName("发布图文带标签：status 恒为 0、userId 归属正确、标签关联落库、不写 video_meta")
    void publishesImageWithTags() {
        // 传 2 个标签，库里 2 个都在
        when(tagMapper.selectCount(any())).thenReturn(2L);

        ContentCreateDTO d = dto(1, "我的第一篇图文", List.of(1L, 2L));
        d.setContentText("正文内容");

        ContentPublishVO vo = service.publish(7L, d);

        // 契约 2.5：先审后发，发布侧给不出 status=1（决策 5）
        assertEquals(0, vo.getStatus().intValue());

        ArgumentCaptor<Content> captor = ArgumentCaptor.forClass(Content.class);
        verify(contentMapper).insert(captor.capture());
        Content saved = captor.getValue();
        assertEquals(7L, saved.getUserId());
        assertEquals((byte) 1, saved.getType());
        assertEquals("我的第一篇图文", saved.getTitle());
        assertEquals("正文内容", saved.getContentText());
        assertEquals(0, saved.getStatus().intValue());

        // 标签关联委托给共用的 bindTags（发布 = 旧关联空集，差集天然全插，决策 6）
        verify(contentTagRelService).bindTags(saved.getId(), List.of(1L, 2L));

        // 图文不碰 video_meta
        verify(videoMetaService, never()).save(any(VideoMeta.class));
    }

    @Test
    @DisplayName("标签不存在：抛 2008，content 一个字节都没写（校验在写之前 = 最便宜的失败）")
    void rejectsMissingTag() {
        // 传 2 个 id 只找到 1 个
        when(tagMapper.selectCount(any())).thenReturn(1L);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.publish(7L, dto(1, "标题", List.of(1L, 99L))));

        assertEquals(2008, e.getCode());
        verify(contentMapper, never()).insert(any(Content.class));
        verify(contentTagRelService, never()).bindTags(any(), anyList());
    }

    @Test
    @DisplayName("tagIds 去重：[1,1,2] 按 [1,2] 校验与绑定，rel 表不会出现重复关联")
    void deduplicatesTagIds() {
        // distinct 后是 2 个 id；若实现没去重，found(2) != 3 会误判 2008，此测试即失败
        when(tagMapper.selectCount(any())).thenReturn(2L);

        service.publish(7L, dto(1, "标题", List.of(1L, 1L, 2L)));

        verify(contentTagRelService).bindTags(any(), tagListCaptor.capture());
        assertEquals(List.of(1L, 2L), tagListCaptor.getValue());
    }

    @Test
    @DisplayName("type=2 缺 videoUrl：400（跨字段校验归 Service 卫语句），且不写库")
    void rejectsVideoWithoutUrl() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.publish(7L, dto(2, "视频", List.of())));

        assertEquals(400, e.getCode());
        verify(contentMapper, never()).insert(any(Content.class));
    }

    @Test
    @DisplayName("type=2 缺 duration：400，且不写库")
    void rejectsVideoWithoutDuration() {
        ContentCreateDTO d = dto(2, "视频", List.of());
        d.setVideoUrl("https://cdn.example.com/v.mp4");

        BusinessException e = assertThrows(BusinessException.class, () -> service.publish(7L, d));

        assertEquals(400, e.getCode());
        verify(contentMapper, never()).insert(any(Content.class));
    }

    @Test
    @DisplayName("type=2 完整：video_meta 落库并关联 contentId")
    void savesVideoMetaForVideo() {
        when(tagMapper.selectCount(any())).thenReturn(1L);

        ContentCreateDTO d = dto(2, "视频", List.of(9L));
        d.setVideoUrl("https://cdn.example.com/v.mp4");
        d.setDuration(180);
        d.setResolution("1080p");
        d.setFileSize(1024000L);

        service.publish(7L, d);

        ArgumentCaptor<VideoMeta> captor = ArgumentCaptor.forClass(VideoMeta.class);
        verify(videoMetaService).save(captor.capture());
        assertEquals("https://cdn.example.com/v.mp4", captor.getValue().getVideoUrl());
        assertEquals(180, captor.getValue().getDuration().intValue());
        assertEquals("1080p", captor.getValue().getResolution());
        assertEquals(1024000L, captor.getValue().getFileSize());
    }

    @Test
    @DisplayName("未登录（绕过网关直调）：401，连标签校验都不发起")
    void rejectsMissingUser() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.publish(null, dto(1, "标题", List.of())));

        assertEquals(401, e.getCode());
        verify(tagMapper, never()).selectCount(any());
        verify(contentMapper, never()).insert(any(Content.class));
    }

    @Test
    @DisplayName("绑定标签失败：异常必须传播出去，且插入确实发生过（真实回滚由 H2 集成测试证明）")
    void propagatesWhenBindingFails() {
        when(tagMapper.selectCount(any())).thenReturn(1L);
        doThrow(new RuntimeException("模拟批量插入超时")).when(contentTagRelService).bindTags(any(), anyList());

        assertThrows(RuntimeException.class, () -> service.publish(7L, dto(1, "标题", List.of(1L))));

        // 关键断言：插入发生在绑定之前 —— 两笔写都在事务里，真实回滚才能保全两者
        verify(contentMapper).insert(any(Content.class));
    }

    @Test
    @DisplayName("零草稿焦虑：contentText 为空也能发（契约 2.5 刻意设计），无标签则不发起查库")
    void allowsEmptyContentText() {
        ContentCreateDTO d = dto(1, "只有标题", null);

        ContentPublishVO vo = service.publish(7L, d);

        assertEquals(0, vo.getStatus().intValue());
        ArgumentCaptor<Content> captor = ArgumentCaptor.forClass(Content.class);
        verify(contentMapper).insert(captor.capture());
        assertNull(captor.getValue().getContentText());
        // 无标签：跳过存在性校验（空集合进 IN () 是 SQL 语法错误），绑定空集
        verify(tagMapper, never()).selectCount(any());
        verify(contentTagRelService).bindTags(any(), eq(List.of()));
    }
}
