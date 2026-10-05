package com.codemark.interaction.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 弹幕的对外结构（契约 3.6 响应 / 3.7 响应 / 3.8 推送体）。
 *
 * <p><b>三处共用同一个结构</b>：契约 3.8 明写「推送消息体：同 3.7 响应的 Danmaku 结构
 * （保持一致，前端一套渲染逻辑）」。这不是巧合，是刻意对齐 ——
 * 前端区分「历史弹幕」与「实时弹幕」两套解析路径是很常见的返工来源。</p>
 *
 * <p>为什么不用 Entity 直接返回：契约 3.6 的字段表只有 7 个，
 * 而 {@link com.codemark.interaction.entity.Danmaku} 还有 {@code userId} 与
 * {@code updatedAt}。直接返回会把「谁发的」暴露给所有观众 ——
 * 弹幕场景下这等于把用户 ID 公开给任何抓包的人。</p>
 */
@Getter
@Setter
@Schema(name = "DanmakuVO", description = "弹幕")
public class DanmakuVO {

    @Schema(description = "弹幕 ID")
    private Long id;

    @Schema(description = "所属视频")
    private Long contentId;

    @Schema(description = "内容，≤64 字符")
    private String text;

    @Schema(description = "出现时间点（秒，浮点）")
    private BigDecimal playTime;

    @Schema(description = "十六进制颜色")
    private String color;

    @Schema(description = "1 滚动 2 顶部 3 底部")
    private Byte mode;

    @Schema(description = "发送时间，ISO-8601")
    private LocalDateTime createdAt;
}