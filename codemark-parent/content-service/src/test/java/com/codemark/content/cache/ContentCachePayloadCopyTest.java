package com.codemark.content.cache;

import com.codemark.content.vo.AuthorBriefVO;
import com.codemark.content.vo.TagBriefVO;
import com.codemark.content.vo.VideoMetaVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Day27：缓存载荷拷贝契约（B4）——存时拷、读时拷缺一侧，业务一次 set 就污染缓存。
 */
class ContentCachePayloadCopyTest {

    private ContentCachePayload payload() {
        ContentCachePayload p = new ContentCachePayload();
        p.setId(1001L);
        p.setUserId(7L);
        p.setTitle("标题A");
        p.setType(1);
        p.setStatus(1);
        p.setLikeCount(5);
        p.setCommentCount(2);
        p.setCoverUrl("http://x/1.jpg");
        TagBriefVO tag = new TagBriefVO();
        tag.setId(1L);
        tag.setTagName("Java");
        tag.setSort(0);
        p.setTags(new ArrayList<>(List.of(tag)));
        VideoMetaVO video = new VideoMetaVO();
        video.setVideoUrl("http://x/v.mp4");
        video.setDuration(60);
        video.setResolution("1080p");
        video.setFileSize(1024);
        p.setVideo(video);
        p.setCreatedAt(LocalDateTime.of(2026, 1, 1, 12, 0));
        return p;
    }

    @Test
    @DisplayName("copy 返回新对象，不是同一个引用（B4 的前提）")
    void copyIsANewInstance() {
        ContentCachePayload original = payload();

        assertThat(original.copy()).isNotSameAs(original);
    }

    @Test
    @DisplayName("🔴 修改副本的标量字段，原件不变（B4）")
    void scalarFieldsAreIndependent() {
        ContentCachePayload original = payload();
        ContentCachePayload copy = original.copy();

        copy.setTitle("被污染了");
        copy.setStatus(2);
        copy.setLikeCount(99);

        assertThat(original.getTitle()).isEqualTo("标题A");
        assertThat(original.getStatus()).isEqualTo(1);
        assertThat(original.getLikeCount()).isEqualTo(5);
    }

    @Test
    @DisplayName("🔴 修改副本的 tags 列表结构，原件不受影响（B4：List 不是共享引用）")
    void tagsListStructureIsIndependent() {
        ContentCachePayload original = payload();
        ContentCachePayload copy = original.copy();

        copy.getTags().add(new TagBriefVO());

        assertThat(original.getTags()).hasSize(1);
    }

    @Test
    @DisplayName("🔴 修改副本的 tag 元素内部字段，原件不受影响（B4：逐元素拷贝，教学页 LIST_TYPE 坑）")
    void tagElementsAreIndependent() {
        ContentCachePayload original = payload();
        ContentCachePayload copy = original.copy();

        copy.getTags().get(0).setTagName("被污染了");

        assertThat(original.getTags().get(0).getTagName()).isEqualTo("Java");
    }

    @Test
    @DisplayName("🔴 修改副本的 video 对象内部字段，原件不受影响（B4：嵌套对象也要拷）")
    void videoObjectIsIndependent() {
        ContentCachePayload original = payload();
        ContentCachePayload copy = original.copy();

        copy.getVideo().setDuration(999);

        assertThat(original.getVideo().getDuration()).isEqualTo(60);
    }

    @Test
    @DisplayName("🔴 Day35 P1：修改副本的 author 字段，原件不变（B4：作者快照也要深拷贝）")
    void authorObjectIsIndependent() {
        ContentCachePayload original = payload();
        AuthorBriefVO author = new AuthorBriefVO();
        author.setId(7L);
        author.setNickname("阿七");
        original.setAuthor(author);

        original.copy().getAuthor().setNickname("被污染了");

        assertThat(original.getAuthor().getNickname()).isEqualTo("阿七");
    }

    @Test
    @DisplayName("createdAt 拷贝后值相等（B1：命中与回源响应逐字段相同）")
    void createdAtIsCopiedByValue() {
        ContentCachePayload original = payload();

        assertThat(original.copy().getCreatedAt()).isEqualTo(LocalDateTime.of(2026, 1, 1, 12, 0));
    }

    @Test
    @DisplayName("🔴 null 字段拷贝后仍是 null，不抛异常也不填 0（E15）")
    void nullFieldsStayNull() {
        ContentCachePayload empty = new ContentCachePayload();

        // copy() 若对 null 字段抛异常，测试直接红，无需额外断言
        ContentCachePayload copy = empty.copy();

        assertThat(copy.getId()).isNull();
        assertThat(copy.getTags()).isNull();
        assertThat(copy.getVideo()).isNull();
        assertThat(copy.getCreatedAt()).isNull();
    }
}
