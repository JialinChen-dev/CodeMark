package com.codemark.content.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * 发布内容的请求体，契约见 {@code frontend/docs/api.md} 2.5。
 *
 * <h3>字段清单就是白名单（Day12 决策 5）</h3>
 * <p>这里<b>没有</b> {@code status}、{@code viewCount}、{@code likeCount}、{@code userId} ——
 * 发布侧没有任何路径能把内容直接写成「已发布」，也没有任何路径能伪造浏览量。
 * 安全设计的高阶形态是让恶意输入无处可放，而不是接收后再拦截它：
 * 攻击者 POST {@code {"status":1}} 时，Jackson 找不到对应字段，静默忽略。</p>
 *
 * <h3>校验分工（Day12 决策 4）</h3>
 * <ul>
 *   <li>本类只放<b>单字段静态规则</b>（无 IO、声明式），由 Controller 的 {@code @Valid} 触发；</li>
 *   <li>跨字段联动（type=2 时 videoUrl/duration 必填）注解写不出来，去 Service 卫语句；</li>
 *   <li>需要查库的校验（tagId 是否存在）去 Service，抛 2008。</li>
 * </ul>
 *
 * <p>{@code contentText} 只加 {@code @Size} 不加 {@code @NotBlank} 是刻意的：
 * 契约允许为空，服务于「零草稿焦虑」的低门槛发布（只写标题+标签即可发）。
 * 注意 {@code @Size} 对 {@code null} 放行，而 {@code @NotBlank} 才拦截 null —— 两者不能互相替代。</p>
 */
@Getter
@Setter
public class ContentCreateDTO {

    @NotBlank(message = "标题不能为空")
    @Size(max = 128, message = "标题最长 128 字")
    private String title;

    /** 内容类型：1 图文 2 视频 */
    @NotNull(message = "内容类型不能为空")
    @Min(value = 1, message = "内容类型不合法")
    @Max(value = 2, message = "内容类型不合法")
    private Integer type;

    /** 图文正文 / 视频简介，允许为空（零草稿焦虑） */
    @Size(max = 20000, message = "正文最长 20000 字")
    private String contentText;

    @Size(max = 255, message = "封面地址最长 255 字")
    private String coverUrl;

    /** 仅 type=2 必填，校验在 Service 卫语句（跨字段联动，注解表达不了） */
    @Size(max = 255, message = "视频地址最长 255 字")
    private String videoUrl;

    /** 仅 type=2 必填，秒。@Valid 层拦下 0/负数（0 秒视频是无意义输入） */
    @Min(value = 1, message = "视频时长至少 1 秒")
    private Integer duration;

    /** 仅 type=2，可选，如 1080p */
    @Size(max = 32, message = "分辨率最长 32 字")
    private String resolution;

    /** 仅 type=2，可选，字节。用 Long 防大文件溢出 int（雪花场景下 JSON 数字无差别） */
    private Long fileSize;

    /** 最多 5 个；ID 以字符串传输（前端防精度丢失），Jackson 自动转 Long */
    @Size(max = 5, message = "标签最多 5 个")
    private List<Long> tagIds;
}
