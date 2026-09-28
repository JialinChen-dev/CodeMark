package com.codemark.content.dto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 排序参数归一化（契约 api.md 2.2 + Day13 决策 3）。
 *
 * <p>sort 用枚举字符串而非数字，非法值回退 latest —— 与分页参数同一口径：
 * 筛选类参数宽容回退，绝不报 400。不暴露 orderBy/direction 这类数据库字段名，
 * 二期加 recommend 只改枚举，不动契约。</p>
 */
class ContentSortTest {

    @Test
    @DisplayName("未传 / 空白 → latest")
    void latestWhenBlank() {
        assertThat(ContentSort.from(null)).isEqualTo(ContentSort.LATEST);
        assertThat(ContentSort.from("")).isEqualTo(ContentSort.LATEST);
        assertThat(ContentSort.from("  ")).isEqualTo(ContentSort.LATEST);
    }

    @Test
    @DisplayName("非法值 → latest（不当错误处理）")
    void latestWhenUnknown() {
        assertThat(ContentSort.from("junk")).isEqualTo(ContentSort.LATEST);
        assertThat(ContentSort.from("orderBy")).isEqualTo(ContentSort.LATEST);
    }

    @Test
    @DisplayName("大小写不敏感，含首尾空白")
    void caseInsensitive() {
        assertThat(ContentSort.from("hot")).isEqualTo(ContentSort.HOT);
        assertThat(ContentSort.from(" HOT ")).isEqualTo(ContentSort.HOT);
        assertThat(ContentSort.from("Latest")).isEqualTo(ContentSort.LATEST);
    }
}
