package com.codemark.content.cache;

import com.codemark.content.vo.AuthorBriefVO;
import com.codemark.content.vo.TagBriefVO;
import com.codemark.content.vo.VideoMetaVO;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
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

    /**
     * 作者快照（Day35 P1）：随详情一起缓存，命中路径不再发同步 Feign。
     *
     * <p>
     * 原设计（Day26）刻意留空、命中仍走 AuthorAssembler —— 实测 400 并发时
     * 200 个 Tomcat 线程里有 180 个阻塞在这次跨服务调用上。昵称/头像变更频率极低，
     * 用「详情缓存 TTL 内可能陈旧」换掉每请求一次网络往返，是弱一致字段的正常取舍。
     * </p>
     *
     * <p>
     * 兼容旧载荷：上线前写入的缓存没有该字段，反序列化后为 null，
     * 命中路径回落 Feign —— 一次性代价，等 TTL 自然过期后全部带快照。
     * 因此这里不做「命中回填」，保住 B1「命中路径不写缓存」。
     * </p>
     */
    private AuthorBriefVO author;

    /** 空值标记：true 表示“这个 id 不存在”的结论，不是内容数据 */
    @JsonProperty("__empty")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean empty;

    /** 空标记只写 L2，不进 L1 */
    public static ContentCachePayload emptyMarker() {
        ContentCachePayload marker = new ContentCachePayload();
        marker.setEmpty(Boolean.TRUE);
        return marker;
    }

    public boolean isEmptyMarker() {
        return Boolean.TRUE.equals(empty);
    }

    /** L1 进出缓存都必须过这里（B4）：标量逐字段，tags 逐元素，video/author 整对象 */
    public ContentCachePayload copy() {
        ContentCachePayload copy = new ContentCachePayload();
        copy.setId(id);
        copy.setUserId(userId);
        copy.setTitle(title);
        copy.setType(type);
        copy.setStatus(status);
        copy.setContentText(contentText);
        copy.setLikeCount(likeCount);
        copy.setCommentCount(commentCount);
        copy.setCreatedAt(createdAt);
        copy.setCoverUrl(coverUrl);
        // tags 必须换新列表 + 新元素，共享元素引用一次 set 就污染原件
        if (tags != null) {
            List<TagBriefVO> copiedTags = new ArrayList<>(tags.size());
            for (TagBriefVO tag : tags) {
                copiedTags.add(copyTag(tag));
            }
            copy.setTags(copiedTags);
        }
        copy.setVideo(copyVideo(video));
        copy.setAuthor(copyAuthor(author));
        copy.setEmpty(empty);
        return copy;
    }

    private static AuthorBriefVO copyAuthor(AuthorBriefVO author) {
        if (author == null) {
            return null;
        }
        AuthorBriefVO copy = new AuthorBriefVO();
        copy.setId(author.getId());
        copy.setNickname(author.getNickname());
        copy.setAvatar(author.getAvatar());
        return copy;
    }

    private static TagBriefVO copyTag(TagBriefVO tag) {
        if (tag == null) {
            return null;
        }
        TagBriefVO copy = new TagBriefVO();
        copy.setId(tag.getId());
        copy.setTagName(tag.getTagName());
        copy.setSort(tag.getSort());
        return copy;
    }

    private static VideoMetaVO copyVideo(VideoMetaVO video) {
        if (video == null) {
            return null;
        }
        VideoMetaVO copy = new VideoMetaVO();
        copy.setVideoUrl(video.getVideoUrl());
        copy.setDuration(video.getDuration());
        copy.setResolution(video.getResolution());
        copy.setFileSize(video.getFileSize());
        return copy;
    }
}
