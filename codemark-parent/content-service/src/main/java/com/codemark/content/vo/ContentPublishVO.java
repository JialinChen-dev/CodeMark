package com.codemark.content.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 发布结果：契约见 api.md 2.5 —— 响应 {@code { "id": "string", "status": 0 }}。
 *
 * <p>把模糊的「发布成功」变成可见的状态：前端在发布成功页据此明确告诉用户
 * 「已提交，审核通过后展示」。status 硬编码 0 由 Service 保证（Day12 决策 5：
 * 发布侧没有任何路径能给出 1）。</p>
 *
 * <p>id 是雪花 Long，全局 Jackson 已配置 Long → String 序列化
 * （见 common 的 JacksonConfig，防前端 2^53 精度丢失），VO 里保持 Long 即可，
 * 与实体/其他 VO 一致，不需要在字段上重复标注。</p>
 */
@Schema(name = "ContentPublishVO", description = "发布内容结果")
public class ContentPublishVO {

    @Schema(description = "新建内容 ID（字符串形式的雪花 ID）")
    private final Long id;

    @Schema(description = "初始状态：0 待审核")
    private final Integer status;

    private ContentPublishVO(Long id, Integer status) {
        this.id = id;
        this.status = status;
    }

    public static ContentPublishVO of(Long id, Integer status) {
        return new ContentPublishVO(id, status);
    }

    public Long getId() {
        return id;
    }

    public Integer getStatus() {
        return status;
    }
}
