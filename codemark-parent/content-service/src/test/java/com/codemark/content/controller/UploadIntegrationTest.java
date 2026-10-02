package com.codemark.content.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 上传端点的契约集成测试（api.md 2.9.1 + 0.3「HTTP 状态码必须与 code 一致」）。
 *
 * <p>单测验不了的东西在这里验：路径 {@code /api/content/upload} 真的有映射、
 * {@code @RequestParam} 的名字没写错、multipart 能被解析、
 * 以及最关键的 —— <b>失败时 HTTP 状态码不是 200</b>。
 * 全局处理器若少了 {@code ResponseEntity.status(...)}，这里会立刻红。</p>
 *
 * <p>顺带承担一项：本模块的 {@code ContentServiceApplicationTests} 是脚手架残留（@Disabled），
 * 全上下文没有其他用例拉起过，新增 Bean 装配不上只能等联调才发现。这个用例启动完整容器，
 * 等于把装配检查也做了。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class UploadIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("上传成功：HTTP 200 + code 200 + url 是 /media/cover/yyyy/MM/uuid.png")
    void uploads() throws Exception {
        mockMvc.perform(multipart("/api/content/upload")
                        .file(new MockMultipartFile("file", "cover.png", "image/png", pngBytes()))
                        .param("type", "cover")
                        .header("X-User-Id", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.url").value(startsWith("/media/cover/")))
                .andExpect(jsonPath("$.data.url").value(endsWith(".png")))
                .andExpect(jsonPath("$.data.fileName").value(endsWith(".png")));
    }

    @Test
    @DisplayName("超大小 → HTTP 400 + code 2007：不是 200 包着失败，也不是 500")
    void rejectsOversizeWithHttp400() throws Exception {
        byte[] tooBig = new byte[5 * 1024 * 1024 + 1];
        System.arraycopy(pngBytes(), 0, tooBig, 0, 8);

        mockMvc.perform(multipart("/api/content/upload")
                        .file(new MockMultipartFile("file", "cover.png", "image/png", tooBig))
                        .param("type", "cover")
                        .header("X-User-Id", "7"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(2007));
    }

    @Test
    @DisplayName("type=video → HTTP 400 + code 400（本端点不接受视频，不是 2006）")
    void rejectsVideo() throws Exception {
        mockMvc.perform(multipart("/api/content/upload")
                        .file(new MockMultipartFile("file", "a.png", "image/png", pngBytes()))
                        .param("type", "video")
                        .header("X-User-Id", "7"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("缺 file 表单字段 → HTTP 400，由 MissingServletRequestParameter 兜住")
    void rejectsMissingFile() throws Exception {
        mockMvc.perform(multipart("/api/content/upload")
                        .param("type", "cover")
                        .header("X-User-Id", "7"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("不带 X-User-Id → 401：上传不在白名单，匿名一律挡在门外")
    void requiresLogin() throws Exception {
        mockMvc.perform(multipart("/api/content/upload")
                        .file(new MockMultipartFile("file", "cover.png", "image/png", pngBytes()))
                        .param("type", "cover"))
                .andExpect(status().isUnauthorized());
    }

    /** 8 字节 PNG 头 + 填充，够嗅探用 */
    private byte[] pngBytes() {
        byte[] body = new byte[64];
        byte[] pngHead = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(pngHead, 0, body, 0, pngHead.length);
        return body;
    }
}
