package com.codemark.content.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 魔数判定表：每个用例对应一种「扩展名说是图片、实际不是」或「是图片但被误判」的输入。
 */
class FileMagicTest {

    @Test
    @DisplayName("JPEG 头 → jpg（.jpeg 与 .jpg 是同一种格式，统一输出 jpg）")
    void detectsJpeg() {
        assertEquals("jpg", FileMagic.sniff(head("FFD8FF", 0)));
    }

    @Test
    @DisplayName("PNG 头 → png")
    void detectsPng() {
        assertEquals("png", FileMagic.sniff(head("89504E470D0A1A0A", 0)));
    }

    @Test
    @DisplayName("WEBP 头 → webp：第二段标记在第 8~11 字节")
    void detectsWebp() {
        assertEquals("webp", FileMagic.sniff(head("52494646", 0, "57454250", 8)));
    }

    @Test
    @DisplayName("RIFF 开头但不是 WEBP —— AVI 也是 RIFF，不能只看前 4 字节")
    void rejectsRiffButNotWebp() {
        assertNull(FileMagic.sniff(head("52494646", 0, "41564920", 8)));
    }

    @Test
    @DisplayName("只改了扩展名的文本文件：一个字节都不像图片")
    void rejectsPlainText() {
        assertNull(FileMagic.sniff("<?php system(1); ?>".getBytes()));
    }

    @Test
    @DisplayName("文件头不足 12 字节 → null，不越界、不误判")
    void rejectsTooShort() {
        assertNull(FileMagic.sniff(new byte[]{(byte) 0x89, 'P', 'N', 'G'}));
    }

    /** 在 offset 处摆一段 hex，其余位置填 0 */
    private static byte[] head(String hex, int offset) {
        byte[] head = new byte[FileMagic.HEAD_LEN];
        put(head, offset, hex);
        return head;
    }

    /** 两段：WEBP / AVI 的特征分布在第 0 和第 8 字节 */
    private static byte[] head(String hex0, int offset0, String hex1, int offset1) {
        byte[] head = new byte[FileMagic.HEAD_LEN];
        put(head, offset0, hex0);
        put(head, offset1, hex1);
        return head;
    }

    private static void put(byte[] head, int offset, String hex) {
        for (int j = 0; j < hex.length(); j += 2) {
            head[offset + j / 2] = (byte) Integer.parseInt(hex.substring(j, j + 2), 16);
        }
    }
}
