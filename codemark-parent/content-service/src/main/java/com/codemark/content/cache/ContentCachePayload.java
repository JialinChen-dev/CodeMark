package com.codemark.content.cache;

import com.codemark.content.vo.AuthorBriefVO;
import com.codemark.content.vo.TagBriefVO;
import com.codemark.content.vo.VideoMetaVO;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 内容详情的缓存载荷。
 *
 * <p>
 * 刻意不是 Content 实体：viewCount 不能进缓存（E16，它的变更频率 = 读频率），
 * 独立载荷类让「什么能进缓存」变成编译期事实，反射测试钉死字段清单。
 * </p>
 */
@Data
public class ContentCachePayload {

    private Long id;

    private Long userId;

    private String title;

    /** 1 图文 2 视频 */
    private Integer type;

    /** 0 待审核 1 已发布 2 已下架 —— 命中路径的可见性判定靠它（E12） */
    private Integer status;

    private String contentText;

    private Integer likeCount;

    private Integer commentCount;

    private LocalDateTime createdAt;

    private String coverUrl;

    private List<TagBriefVO> tags;

    private VideoMetaVO video;

    /** 预留字段，恒 null：作者昵称已拍板不缓存，命中仍走 AuthorAssembler 实时取 */
    private AuthorBriefVO author;
}
