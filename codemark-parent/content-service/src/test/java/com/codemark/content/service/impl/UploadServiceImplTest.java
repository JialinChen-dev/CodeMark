package com.codemark.content.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.content.config.UploadLimitsProperties;
import com.codemark.content.vo.UploadVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 上传四道关的行为契约（api.md 2.9.1 + Day15 验收红灯）。
 *
 * <p>不启 Spring、不连库：Service 只依赖「一个根目录 + 一个 MultipartFile」，
 * 这两样都能直接给，没必要为它拉起整个容器。用 {@code @TempDir} 当存储根，
 * 每个用例一个干净目录，跑完由 JUnit 清掉。</p>
 */
class UploadServiceImplTest {

    private static final long COVER_MAX = 5L * 1024 * 1024;

    @TempDir
    Path tempDir;

    private UploadServiceImpl uploadService;

    @BeforeEach
    void setUp() {
        // 漂移点 P6 收敛后，上限由 UploadLimitsProperties 提供；这里显式给「与 .env 相同的值」，
        // 而不是让被测类自己去猜默认值 —— 少了这个显式值，测试绿也可能只是碰上了默认值
        UploadLimitsProperties limits = new UploadLimitsProperties();
        limits.setSingleMaxMb(5);
        limits.setVideoMaxMb(2048);
        limits.setChunkMaxMb(10);
        limits.setMaxChunks(2000);
        uploadService = new UploadServiceImpl(tempDir.toString(), limits);
    }

    @Test
    @DisplayName("上传成功：URL 严格是 /media/{type}/{yyyy}/{MM}/{uuid}.{ext}，且真的落在对应目录")
    void uploadsAndStoresUnderRoot() throws IOException {
        UploadVO vo = uploadService.upload(png("cover.png"), "cover");

        assertThat(vo.getUrl()).matches("/media/cover/\\d{4}/\\d{2}/[0-9a-f\\-]{36}\\.png");
        assertThat(vo.getFileName()).matches("[0-9a-f\\-]{36}\\.png");
        assertThat(vo.getSize()).isEqualTo(64);
        // URL 与落盘路径必须逐段对齐：去掉 /media/ 前缀就是根目录下的相对路径
        Path stored = tempDir.resolve(vo.getUrl().replaceFirst("^/media/", ""));
        assertThat(stored).exists();
    }

    @Test
    @DisplayName("落盘内容完整且 UUID 重命名 —— 原始文件名一个字符都没进磁盘")
    void writesFullContentAndRenames() throws IOException {
        byte[] png = withPngHead(64);
        UploadVO vo = uploadService.upload(new MockMultipartFile("file", "../../evil.png", "image/png", png), "cover");

        Path stored = tempDir.resolve(vo.getUrl().replaceFirst("^/media/", ""));
        assertThat(Files.readAllBytes(stored)).isEqualTo(png);
        assertThat(vo.getFileName()).doesNotContain("evil").doesNotContain("..");
    }

    @Test
    @DisplayName("原子落盘：成功之后磁盘上没有 .part 临时文件残留")
    void leavesNoTempFileAfterSuccess() throws IOException {
        uploadService.upload(png("cover.png"), "cover");

        assertNoTempResidue();
    }

    @Test
    @DisplayName("type=attachment 是系统里根本不存在的类型 → 2006")
    void rejectsUnknownType() {
        assertThatThrownBy(() -> uploadService.upload(png("a.png"), "attachment"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.FILE_TYPE_UNSUPPORTED.getCode());
    }

    @Test
    @DisplayName("type=video 是合法类型但本端点不接受 → 400（不是 2006）")
    void rejectsVideoWithParamError() {
        assertThatThrownBy(() -> uploadService.upload(png("a.png"), "video"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.PARAM_INVALID.getCode());
    }

    @Test
    @DisplayName("空文件 → 400 参数层，不新造业务码")
    void rejectsEmptyFile() {
        assertThatThrownBy(() -> uploadService.upload(new MockMultipartFile("file", "a.png", "image/png", new byte[0]), "cover"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.PARAM_INVALID.getCode());
    }

    @Test
    @DisplayName("声明大小超限 → 2007，且磁盘上不留下任何文件")
    void rejectsOversize() throws IOException {
        byte[] tooBig = withPngHead((int) COVER_MAX + 1);

        assertThatThrownBy(() -> uploadService.upload(new MockMultipartFile("file", "big.png", "image/png", tooBig), "cover"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.FILE_TOO_LARGE.getCode());

        assertNoTempResidue();
    }

    @Test
    @DisplayName("声明大小撒谎（说 1KB 实际 6MB）→ 2007：真实防线是写入时计数，不是 getSize()")
    void rejectsLyingSize() throws IOException {
        byte[] real = withPngHead((int) COVER_MAX + 1024);
        MultipartFile lying = mock(MultipartFile.class);
        when(lying.isEmpty()).thenReturn(false);
        when(lying.getSize()).thenReturn(1024L);
        // 每次 getInputStream 都返回新流 —— 真实 MultipartFile 就是这个语义（嗅探读头、落盘读整体）
        when(lying.getInputStream()).thenAnswer(inv -> new ByteArrayInputStream(real));

        assertThatThrownBy(() -> uploadService.upload(lying, "cover"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.FILE_TOO_LARGE.getCode());

        assertNoTempResidue();
    }

    @Test
    @DisplayName("只改扩展名的木马（内容是一句话木马）→ 2006，且一个字节都不落盘")
    void rejectsRenamedMalware() throws IOException {
        byte[] shell = "<?php system($_GET['c']); ?>".repeat(20).getBytes();

        assertThatThrownBy(() -> uploadService.upload(new MockMultipartFile("file", "avatar.jpg", "image/jpeg", shell), "avatar"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.FILE_TYPE_UNSUPPORTED.getCode());

        assertNoTempResidue();
    }

    @Test
    @DisplayName("WEBP 能被识别 —— 它的标记在第 8~11 字节，只读 8 字节会漏判")
    void acceptsWebp() throws IOException {
        UploadVO vo = uploadService.upload(webp("cover.webp"), "cover");

        assertThat(vo.getUrl()).endsWith(".webp");
        assertThat(tempDir.resolve(vo.getUrl().replaceFirst("^/media/", ""))).exists();
    }

    @Test
    @DisplayName("RIFF 开头但不是 WEBP（AVI 也是 RIFF）→ 2006")
    void rejectsNonWebpRiff() {
        byte[] avi = "RIFF____AVI LIST".getBytes();

        assertThatThrownBy(() -> uploadService.upload(new MockMultipartFile("file", "a.webp", "image/webp", avi), "cover"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.FILE_TYPE_UNSUPPORTED.getCode());
    }

    @Test
    @DisplayName("avatar 与 cover 分开存目录：URL 里的 type 段就是落盘的一级目录")
    void separatesByType() throws IOException {
        UploadVO cover = uploadService.upload(png("cover.png"), "cover");
        UploadVO avatar = uploadService.upload(png("avatar.png"), "avatar");

        assertThat(cover.getUrl()).startsWith("/media/cover/");
        assertThat(avatar.getUrl()).startsWith("/media/avatar/");
        assertThat(tempDir.resolve(cover.getUrl().replaceFirst("^/media/", ""))).exists();
        assertThat(tempDir.resolve(avatar.getUrl().replaceFirst("^/media/", ""))).exists();
    }

    // ---------- 辅助 ----------

    private void assertNoTempResidue() throws IOException {
        try (Stream<Path> files = Files.walk(tempDir)) {
            assertThat(files.filter(Files::isRegularFile)
                            .map(p -> p.getFileName().toString()))
                    .noneMatch(name -> name.endsWith(".part"));
        }
    }

    private MultipartFile png(String originalName) {
        return new MockMultipartFile("file", originalName, "image/png", withPngHead(64));
    }

    private MultipartFile webp(String originalName) {
        byte[] head = new byte[12];
        byte[] riff = "RIFF".getBytes();
        byte[] webpTag = "WEBP".getBytes();
        System.arraycopy(riff, 0, head, 0, 4);
        System.arraycopy(webpTag, 0, head, 8, 4);
        return new MockMultipartFile("file", originalName, "image/webp", head);
    }

    /** 真 PNG 头 + 填充，长度由调用方决定（超限用例要用它造大文件） */
    private byte[] withPngHead(int total) {
        byte[] body = new byte[Math.max(total, 12)];
        byte[] pngHead = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(pngHead, 0, body, 0, pngHead.length);
        return body;
    }
}
