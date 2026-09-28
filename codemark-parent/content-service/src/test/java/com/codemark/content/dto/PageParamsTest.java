package com.codemark.content.dto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 分页参数归一化（契约 api.md 0.6 + Day13 决策 2）的行为规格。
 *
 * <p>核心是两条刻意的规则：非法值「当作未传」回退默认，以及 size 上限 50 截断。
 * 刻意**不做** clamp —— 那是静默改写语义，调用方永远不知道自己的参数没生效。</p>
 */
class PageParamsTest {

    @Test
    @DisplayName("未传 → 默认 1/10")
    void defaultsWhenNull() {
        PageParams p = PageParams.of(null, null);
        assertThat(p.page()).isEqualTo(1);
        assertThat(p.size()).isEqualTo(10);
    }

    @Test
    @DisplayName("非数字 → 当作未传，回退默认（不是 400）")
    void defaultsWhenNotNumeric() {
        PageParams p = PageParams.of("abc", "xyz");
        assertThat(p.page()).isEqualTo(1);
        assertThat(p.size()).isEqualTo(10);
    }

    @Test
    @DisplayName("空串与空白 → 当作未传")
    void defaultsWhenBlank() {
        PageParams p = PageParams.of("", "  ");
        assertThat(p.page()).isEqualTo(1);
        assertThat(p.size()).isEqualTo(10);
    }

    @Test
    @DisplayName("小于 1 → 当作未传（?size=0 绝不悄悄变成 1 条）")
    void defaultsWhenBelowOne() {
        PageParams p = PageParams.of("0", "-5");
        assertThat(p.page()).isEqualTo(1);
        assertThat(p.size()).isEqualTo(10);
    }

    @Test
    @DisplayName("size 超上限 → 截断 50（合法值的上限约定，不是 clamp 语义）")
    void truncatesSizeAboveMax() {
        PageParams p = PageParams.of("2", "999");
        assertThat(p.page()).isEqualTo(2);
        assertThat(p.size()).isEqualTo(50);
    }

    @Test
    @DisplayName("合法值原样通过（含首尾空白）")
    void passesValidValues() {
        PageParams p = PageParams.of(" 4 ", " 5 ");
        assertThat(p.page()).isEqualTo(4);
        assertThat(p.size()).isEqualTo(5);
    }
}
