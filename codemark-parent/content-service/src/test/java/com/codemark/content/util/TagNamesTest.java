package com.codemark.content.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 标签名规范化的行为契约。
 *
 * <p>这里的每个用例都对应一种「用户以为在建同一个标签，实际会建成两个」的输入变形，
 * 是标签表膨胀出同义词的直接来源。</p>
 */
class TagNamesTest {

    @Test
    @DisplayName("首尾空白被去掉")
    void trimsSurroundingWhitespace() {
        assertEquals("Java", TagNames.normalize("  Java  "));
    }

    @Test
    @DisplayName("全角字符归一为半角 —— 中文输入法下最常见的变形")
    void normalizesFullWidth() {
        assertEquals("Java", TagNames.normalize("Ｊava"));
    }

    @Test
    @DisplayName("中间连续空白折叠成一个")
    void collapsesInnerWhitespace() {
        assertEquals("Java Spring", TagNames.normalize("Java   Spring"));
    }

    @Test
    @DisplayName("大小写原样保留 —— 冲突判定交给数据库 ci 排序规则，展示形态不扭曲")
    void keepsOriginalCase() {
        assertEquals("Java", TagNames.normalize("Java"));
        assertEquals("javaScript", TagNames.normalize("javaScript"));
    }

    @Test
    @DisplayName("纯空白压成空串，由 @NotBlank 拦截")
    void blanksBecomeEmpty() {
        assertEquals("", TagNames.normalize("   "));
    }

    @Test
    @DisplayName("制表符与换行同样算空白")
    void handlesTabsAndNewlines() {
        assertEquals("Java Spring", TagNames.normalize("Java\t\n  Spring"));
    }
}
