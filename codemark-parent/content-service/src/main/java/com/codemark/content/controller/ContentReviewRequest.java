package com.codemark.content.controller;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/**
 * 审核请求体（契约 4.2）：{@code { "status": 1|2, "reason": "..." }}。
 *
 * <h3>⚠️ 刻意没有 {@code operatorId} 字段</h3>
 * <p>操作人只从可信头取。伪造它有两个问题：
 * 一是审计里会出现「谁做的」与「实际谁做的」不一致；
 * 二是把它放进请求体等于邀请调用方填它 ——
 * <b>契约里没有的字段，读文档的人就不会想到它</b>，
 * 这比「解析后再校验」更彻底。</p>
 *
 * <h3>⚠️ {@code reason} 不加 {@code @Size}</h3>
 * <p>长度上限是 <b>trim 之后</b> 255（契约 4.2 第 3 条），
 * 而 {@code @Size} 算的是原始长度。
 * 加上它会出现一种荒唐情况：用户粘贴 254 个字加 10 个空格，
 * trim 后其实合法，却被拦下并提示「理由过长」。
 * 这条规则属于业务，写在 Service 里。</p>
 */
@Schema(name = "ContentReviewRequest", description = "审核请求")
public class ContentReviewRequest {

    /** 目标状态：1 通过 / 2 下架。<b>不允许 0</b>（契约 4.2 第 4 条） */
    @Schema(description = "1 通过 / 2 下架；下架时 reason 必填")
    @NotNull(message = "审核目标状态不能为空")
    private Byte status;

    @Schema(description = "下架理由，trim 后 ≤255 个字符")
    private String reason;

    public Byte getStatus() {
        return status;
    }

    public void setStatus(Byte status) {
        this.status = status;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
