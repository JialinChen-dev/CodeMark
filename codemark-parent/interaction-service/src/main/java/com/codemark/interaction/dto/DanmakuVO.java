package com.codemark.interaction.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 弹幕的对外结构（契约 3.6 响应 / 3.7 响应 / 3.8 推送体）。
 * 三处刻意共用同一结构（契约 3.8 明写），避免前端「历史弹幕/实时弹幕」两套解析路径的返工；
 * 不用 Entity 直接返回是因为它多出 {@code userId}/{@code updatedAt}，会把「谁发的」暴露给所有观众。
 */
@Getter
@Setter
@Schema(name = "DanmakuVO", description = "弹幕")
public class DanmakuVO {

    @Schema(description = "弹幕 ID")
    private Long id;

    @Schema(description = "所属视频")
    private Long contentId;

    @Schema(description = "内容，≤" + DanmakuContract.MAX_TEXT_LENGTH + " 字符")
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