package com.codemark.interaction.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 发送弹幕的请求体（契约 3.7）。
 *
 * <p>DTO 字段清单就是白名单（AGENT.md 红线5）：不拿 Entity 接请求体，
 * 否则客户端能传 id / userId / createdAt，直接污染数据库。</p>
 *
 * <p>{@code color} 与 {@code mode} 不加 {@code @NotNull}：契约里它们是可选的，
 * 默认值由 Service 补（#FFFFFF / 1）。这里写死默认值的话，
 * 「不传」和「传了默认值」在日志与调试时就分不出来了。</p>
 */
@Getter
@Setter
@Schema(name = "DanmakuCreate", description = "发送弹幕")
public class DanmakuCreateDTO {

    @NotNull(message = "contentId 不能为空")
    @Schema(description = "视频内容 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long contentId;

    @NotBlank(message = "弹幕内容不能为空")
    @Size(max = DanmakuContract.MAX_TEXT_LENGTH,
            message = "弹幕内容不能超过 " + DanmakuContract.MAX_TEXT_LENGTH + " 字符")
    @Schema(description = "弹幕文本，" + DanmakuContract.MIN_TEXT_LENGTH + "–"
            + DanmakuContract.MAX_TEXT_LENGTH + " 字符", requiredMode = Schema.RequiredMode.REQUIRED)
    private String text;

    @NotNull(message = "playTime 不能为空")
    @DecimalMin(value = "0.00", message = "playTime 不能为负")
    @Schema(description = "出现时间点（秒，浮点）", requiredMode = Schema.RequiredMode.REQUIRED)
    private BigDecimal playTime;

    @Schema(description = "十六进制颜色，默认 #FFFFFF")
    private String color;

    @Schema(description = "1 滚动 2 顶部 3 底部，默认 1")
    private Byte mode;
}