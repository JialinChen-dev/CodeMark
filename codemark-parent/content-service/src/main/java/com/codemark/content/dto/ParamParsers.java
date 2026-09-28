package com.codemark.content.dto;

/**
 * 查询参数的共享解析器：String → 数字，非法一律 null（= 当未传）。
 *
 * <p>分页参数与筛选参数共用同一口径 —— 提到这里之前，try-parse-回退
 * 的同形逻辑在 PageParams 和 ContentListQuery 里各抄了一份，必然漂移。</p>
 */
public final class ParamParsers {

    private ParamParsers() {
    }

    /** 非数字/空 → null；调用方决定 null 的语义（回退默认或忽略筛选） */
    public static Long longOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static Integer intOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
