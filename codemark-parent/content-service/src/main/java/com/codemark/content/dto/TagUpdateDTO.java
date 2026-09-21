package com.codemark.content.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 修改标签的请求体。字段与 {@link TagCreateDTO} 完全一致，但刻意分开成两个类：
 *
 * <p>将来两处约束出现分歧（例如只允许管理员改排序、不允许改名）时，
 * 分开的类可以各自演进；共用一个类则会在改一处时悄悄影响另一处。</p>
 */
@Data
@Schema(name = "TagUpdateDTO", description = "修改标签请求")
public class TagUpdateDTO {

    @NotBlank(message = "标签名不能为空")
    @Size(max = 32, message = "标签名不能超过 32 字符")
    @Schema(description = "标签名称")
    private String tagName;

    @Schema(description = "排序权重")
    private Integer sort;
}
