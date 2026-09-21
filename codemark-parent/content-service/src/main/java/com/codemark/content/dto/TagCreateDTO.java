package com.codemark.content.dto;


import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class TagCreateDTO {
    @NotBlank(message = "标签名不能为空")
    @Size(max = 32, message = "标签名不能超过 32 字符")
    private String tagName;

    private Integer sort;   // 可选，不传时后端补 0
}
