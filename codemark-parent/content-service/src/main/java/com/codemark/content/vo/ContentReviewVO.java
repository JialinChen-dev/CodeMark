package com.codemark.content.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 审核响应（契约 4.2）：{@code { "id": "string", "status": 1 }}。
 * ⚠️ 同时是 {@code ContentReviewService.review} 的返回类型（不只是 Controller 出参）：
 * 初版 Service 返回只填 id/status 的 {@code Content} 实体，是「一个声称自己是完整内容、实际只有 2/13 字段有值」的对象；
 * 放 {@code vo} 包而非 {@code controller} 包，因为它被 Service 直接引用 —— 放 controller 包等于让 Service 反向依赖 web 层。
 */
@Schema(name = "ContentReviewVO", description = "审核结果")
public class ContentReviewVO {

    private Long id;
    private Byte status;

    public ContentReviewVO() {
    }

    public ContentReviewVO(Long id, Byte status) {
        this.id = id;
        this.status = status;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Byte getStatus() {
        return status;
    }

    public void setStatus(Byte status) {
        this.status = status;
    }
}