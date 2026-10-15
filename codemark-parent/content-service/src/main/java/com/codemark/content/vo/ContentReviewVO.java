package com.codemark.content.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 审核响应（契约 4.2）：{@code { "id": "string", "status": 1 }}。
 *
 * <p>⚠️ 这个类型同时是 {@code ContentReviewService.review} 的<b>返回类型</b>，
 * 不只是 Controller 的出参 —— 初版 Service 返回的是
 * {@code Content} 实体（只填了 id 和 status，其余全 null），
 * 那是「一个声称自己是完整内容、实际只有 2/13 字段有值」的对象。
 * 类型放在 {@code vo} 包而不是 {@code controller} 包也是为此：
 * 它是业务出参，被 Service 直接引用，
 * 放 controller 包等于让 Service 反向依赖 web 层。</p>
 *
 * <p>另有 12 个 VO 都在这个包，单独把它留在 controller 是异类。</p>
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