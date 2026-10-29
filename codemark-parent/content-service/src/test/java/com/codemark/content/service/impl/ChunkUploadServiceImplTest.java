package com.codemark.content.service.impl;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.codemark.common.exception.BusinessException;
import com.codemark.content.config.UploadLimitsProperties;
import com.codemark.content.dto.ChunkInitRequest;
import com.codemark.content.entity.ChunkPart;
import com.codemark.content.entity.ChunkStatus;
import com.codemark.content.entity.ChunkTask;
import com.codemark.content.mapper.ChunkPartMapper;
import com.codemark.content.mapper.ChunkTaskMapper;
import com.codemark.content.vo.ChunkInitVO;
import com.codemark.content.vo.ChunkUploadVO;
import com.codemark.content.vo.UploadVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 分片上传 Service 的行为契约（api.md 2.9.2）。
 *
 * <p><b>Seam</b>：{@code ChunkUploadService} 接口 + 磁盘目录。不启 Spring、不连真库，
 * Mapper 用 Mockito 替身 —— 这一层要验的是「磁盘上到底留下了什么」
 * （分片是否完整、有没有半成品、并发写了几个文件），跟数据库没关系；
 * 拉起容器只会让用例变慢，而且更难构造「CAS 输掉」「记账成功但写盘失败」这类组合。</p>
 *
 * <p>数据库那条线（唯一索引裁决、跨用户、HTTP 状态码、SQL 条数不随分片数增长）
 * 交给 {@code ChunkUploadIntegrationTest} 用 H2 真库验。</p>
 */
class ChunkUploadServiceImplTest {

    private static final long MB = 1024L * 1024;
    private static final String UPLOAD_ID = "a".repeat(32);

    @TempDir
    Path tempDir;

    private Path chunkRoot;
    private Path videoRoot;
    private ChunkTaskMapper taskMapper;
    private ChunkPartMapper partMapper;
    private ChunkUploadServiceImpl service;

    @BeforeEach
    void setUp() {
        chunkRoot = tempDir.resolve("chunk");
        videoRoot = tempDir.resolve("video");
        taskMapper = mock(ChunkTaskMapper.class);
        partMapper = mock(ChunkPartMapper.class);
        service = new ChunkUploadServiceImpl(chunkRoot.toString(), videoRoot.toString(),
                taskMapper, partMapper, limits());
        when(taskMapper.insert(any(ChunkTask.class))).thenReturn(1);
        when(partMapper.insert(any(ChunkPart.class))).thenReturn(1);
    }

    /** 与 .env 相同的四个上限：显式给出来源，不让被测类自己兜底 */
    private static UploadLimitsProperties limits() {
        UploadLimitsProperties limits = new UploadLimitsProperties();
        limits.setSingleMaxMb(5);
        limits.setVideoMaxMb(2048);
        limits.setChunkMaxMb(10);
        limits.setMaxChunks(2000);
        return limits;
    }

    // ==================== init ====================

    @Test
    @DisplayName("init 正常：uploadId 是 32 位小写 hex，needUpload=true，未传过分片")
    void initReturnsUploadId() {
        ChunkInitVO vo = service.init(7L, req("a.mp4", 10 * MB, 5 * MB, 2));

        assertThat(vo.getUploadId()).matches("^[0-9a-f]{32}$");
        assertThat(vo.isNeedUpload()).isTrue();
        assertThat(vo.getUploadedIndexes()).isEmpty();
        assertThat(vo.getUrl()).isNull();
        assertThat(vo.getExpireAt()).isNotBlank();
    }

    @Test
    @DisplayName("init 非 video → 2006")
    void initRejectsNonVideoType() {
        ChunkInitRequest req = new ChunkInitRequest("cover", "a.mp4", 10 * MB, 5 * MB, 2, null);

        assertThatThrownBy(() -> service.init(7L, req))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2006);
    }

    @Test
    @DisplayName("init 非 .mp4 → 2006（fileName 只用于校验扩展名，不进路径）")
    void initRejectsNonMp4() {
        assertThatThrownBy(() -> service.init(7L, req("a.mov", 10 * MB, 5 * MB, 2)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2006);
    }

    @Test
    @DisplayName("init 总大小超过 2GB → 2007")
    void initRejectsOversizeFile() {
        assertThatThrownBy(() -> service.init(7L, req("a.mp4", 2L * 1024 * MB + 1, 10 * MB, 300)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2007);
    }

    @Test
    @DisplayName("init 单片超过 10MB → 400（参数层，不是 2007）")
    void initRejectsOversizeChunk() {
        assertThatThrownBy(() -> service.init(7L, req("a.mp4", 100 * MB, 11 * MB, 10)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(400);
    }

    @Test
    @DisplayName("init totalChunks 与 ceil(fileSize/chunkSize) 不符 → 400")
    void initRejectsWrongChunkCount() {
        assertThatThrownBy(() -> service.init(7L, req("a.mp4", 10 * MB, 5 * MB, 5)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(400);
    }

    @Test
    @DisplayName("init totalChunks 超过 2000 → 400（防伪造超大值撑爆合并）")
    void initRejectsTooManyChunks() {
        assertThatThrownBy(() -> service.init(7L, req("a.mp4", 2001L * MB, 1 * MB, 2001)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(400);
    }

    // ==================== chunk ====================

    @Test
    @DisplayName("uploadId 不匹配白名单 → 400，且一次库都不查（路径穿越的主防线）")
    void chunkRejectsBadUploadIdWithoutQuerying() {
        assertThatThrownBy(() -> service.uploadChunk(7L, "../../etc/passwd", 0, part("AAAA")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(400);

        verify(taskMapper, never()).selectByUploadId(anyString(), any());
    }

    @Test
    @DisplayName("任务不存在 → 2009")
    void chunkRejectsUnknownTask() {
        when(taskMapper.selectByUploadId(anyString(), any())).thenReturn(null);

        assertThatThrownBy(() -> service.uploadChunk(7L, UPLOAD_ID, 0, part("AAAA")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2009);
    }

    @Test
    @DisplayName("任务是别人的 → 2009（404 语义，不用 403，避免泄露该 uploadId 存在）")
    void chunkRejectsOtherOwnersTask() {
        givenTask(8L, 2, 10 * MB);

        assertThatThrownBy(() -> service.uploadChunk(7L, UPLOAD_ID, 0, part("AAAA")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2009);
    }

    @Test
    @DisplayName("任务已合并后再传分片 → 2011")
    void chunkRejectsMergedTask() {
        ChunkTask task = givenTask(7L, 2, 10 * MB);
        task.setStatus(ChunkStatus.MERGED.getCode());

        assertThatThrownBy(() -> service.uploadChunk(7L, UPLOAD_ID, 0, part("AAAA")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2011);
    }

    @Test
    @DisplayName("单片超过 10MB → 2007")
    void chunkRejectsOversizePart() {
        givenTask(7L, 2, 100 * MB);

        MultipartFile big = new MockMultipartFile("file", "0.part", "application/octet-stream",
                new byte[(int) (11 * MB)]);

        assertThatThrownBy(() -> service.uploadChunk(7L, UPLOAD_ID, 0, big))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2007);
    }

    @Test
    @DisplayName("传片成功：磁盘上 0.part 内容与传入一致，且不残留 .tmp")
    void chunkWritesCompletePart() throws IOException {
        givenTask(7L, 2, 10 * MB);

        ChunkUploadVO vo = service.uploadChunk(7L, UPLOAD_ID, 0, part("ABCDE"));

        assertThat(vo.getChunkIndex()).isZero();
        assertThat(vo.getReceived()).isEqualTo(1);
        assertThat(Files.readString(chunkDir().resolve("0.part"))).isEqualTo("ABCDE");
        assertNoTmpResidue();
    }

    @Test
    @DisplayName("重复传同一片 → 幂等：received 不重复计数，磁盘仍只有一份")
    void chunkIsIdempotent() throws IOException {
        givenTask(7L, 2, 10 * MB);
        service.uploadChunk(7L, UPLOAD_ID, 0, part("ABCDE"));

        ChunkUploadVO again = service.uploadChunk(7L, UPLOAD_ID, 0, part("ABCDE"));

        assertThat(again.getReceived()).isEqualTo(1);
        assertThat(partFiles()).hasSize(1);
        assertNoTmpResidue();
    }

    @Test
    @DisplayName("并发传同一片：两次都成功，磁盘只有一份 .part 且内容完整（不是两个流交错写）")
    void concurrentChunkUploadKeepsOneCompletePart() throws Exception {
        givenTask(7L, 2, 10 * MB);

        CountDownLatch ready = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ChunkUploadVO> a = pool.submit(() -> {
                ready.await();
                return service.uploadChunk(7L, UPLOAD_ID, 0, part("ABCDE"));
            });
            Future<ChunkUploadVO> b = pool.submit(() -> {
                ready.await();
                return service.uploadChunk(7L, UPLOAD_ID, 0, part("ABCDE"));
            });
            ready.countDown();

            assertThat(a.get().getReceived()).isEqualTo(1);
            assertThat(b.get().getReceived()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        assertThat(partFiles()).hasSize(1);
        assertThat(Files.readString(chunkDir().resolve("0.part"))).isEqualTo("ABCDE");
        assertNoTmpResidue();
    }

    // ==================== merge ====================

    @Test
    @DisplayName("合并成功：内容 == 各片按数字序拼接，url 在 /media/video/yyyy/MM/ 下，分片目录已清理")
    void mergeConcatenatesInNumericOrder() throws IOException {
        givenTask(7L, 11, 12);
        for (int i = 0; i < 11; i++) {
            service.uploadChunk(7L, UPLOAD_ID, i, part(String.valueOf(i)));
        }
        allowCas();

        UploadVO vo = service.merge(7L, UPLOAD_ID);

        // 自然序会得到 0,1,10,2,...；数字序才是 0..10
        assertThat(Files.readString(stored(vo))).isEqualTo("012345678910");
        assertThat(vo.getSize()).isEqualTo(12);
        assertThat(vo.getUrl()).matches("/media/video/\\d{4}/\\d{2}/[0-9a-f\\-]{36}\\.mp4");
        assertThat(chunkDir()).doesNotExist();
    }

    @Test
    @DisplayName("总量远超缓冲区（24KB / 12 片）：合并结果逐字节正确，流式读写没有截断")
    void mergeLargePayloadIsByteExact() throws IOException {
        int chunks = 12;
        int each = 2000;
        givenTask(7L, chunks, (long) chunks * each);
        for (int i = 0; i < chunks; i++) {
            service.uploadChunk(7L, UPLOAD_ID, i, part("x".repeat(each)));
        }
        allowCas();

        UploadVO vo = service.merge(7L, UPLOAD_ID);

        assertThat(vo.getSize()).isEqualTo((long) chunks * each);
        assertThat(Files.readString(stored(vo))).isEqualTo("x".repeat(chunks * each));
    }

    @Test
    @DisplayName("缺片 → 2010，且不产生任何文件")
    void mergeRejectsMissingChunk() throws IOException {
        givenTask(7L, 3, 3 * MB);
        service.uploadChunk(7L, UPLOAD_ID, 0, part("AAA"));
        allowCas();

        assertThatThrownBy(() -> service.merge(7L, UPLOAD_ID))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2010);

        assertNoVideoFile();
    }

    @Test
    @DisplayName("数量对但序号不连续（盘上是 0、2 而 totalChunks=2）→ 2010：数量对 ≠ 内容对")
    void mergeRejectsNonContiguousIndexes() throws IOException {
        givenTask(7L, 2, 6);
        // 直接铺盘：上传接口会把越界序号挡在前面，所以这种盘上状态只会来自
        // 「清理任务中断」「旧版本留下的目录」之类异常路径 —— 但合并前仍必须再看一眼，
        // 因为一旦放行，产出的就是一个能播但内容错位的视频，接口还返回 200。
        Files.createDirectories(chunkDir());
        Files.writeString(chunkDir().resolve("0.part"), "AAA");
        Files.writeString(chunkDir().resolve("2.part"), "CCC");
        allowCas();

        assertThatThrownBy(() -> service.merge(7L, UPLOAD_ID))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2010);

        assertNoVideoFile();
    }

    @Test
    @DisplayName("字节数不符 → 2010，且半成品被删掉（磁盘上不留坏文件）")
    void mergeDeletesHalfProductOnSizeMismatch() throws IOException {
        // 声明 300 字节 / 2 片，实际每片 5 字节
        givenTask(7L, 2, 300);
        service.uploadChunk(7L, UPLOAD_ID, 0, part("AAAAA"));
        service.uploadChunk(7L, UPLOAD_ID, 1, part("BBBBB"));
        allowCas();

        assertThatThrownBy(() -> service.merge(7L, UPLOAD_ID))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2010);

        // 字节不符 = 输出文件已经写过了，不可信，不允许回退到「继续补片」
        verify(taskMapper, never()).markReopen(UPLOAD_ID);
        assertNoVideoFile();
        assertNoTmpResidue();
    }

    @Test
    @DisplayName("缺片被拒后任务回到 UPLOADING：补上那一片还能合并成功（不是永远只能拿 2011）")
    void incompleteMergeReopensTaskForRetry() throws IOException {
        givenTask(7L, 2, 6);
        service.uploadChunk(7L, UPLOAD_ID, 0, part("AAA"));
        allowCas();

        assertThatThrownBy(() -> service.merge(7L, UPLOAD_ID))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2010);

        // 关键：缺片是可以补的。若不回退，用户补完片再 merge 会被 CAS 挡成 2011 ——
        // 接口刚说「少了第 1 片」，转头又不让人补，等于把人锁死
        verify(taskMapper).markReopen(UPLOAD_ID);

        givenTask(7L, 2, 6);
        service.uploadChunk(7L, UPLOAD_ID, 1, part("BBB"));

        UploadVO vo = service.merge(7L, UPLOAD_ID);

        assertThat(Files.readString(stored(vo))).isEqualTo("AAABBB");
    }

    @Test
    @DisplayName("字节不符的日志必须带 uploadId 与期望/实际字节数，否则线上没法定位")
    void logsUploadIdAndByteNumbersOnMismatch() throws IOException {
        givenTask(7L, 2, 300);
        service.uploadChunk(7L, UPLOAD_ID, 0, part("AAAAA"));
        service.uploadChunk(7L, UPLOAD_ID, 1, part("BBBBB"));
        allowCas();

        Logger logger = (Logger) LoggerFactory.getLogger(ChunkUploadServiceImpl.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThatThrownBy(() -> service.merge(7L, UPLOAD_ID))
                    .isInstanceOf(BusinessException.class);
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list).isNotEmpty();
        assertThat(appender.list.stream().map(ILoggingEvent::getFormattedMessage))
                .anyMatch(msg -> msg.contains(UPLOAD_ID) && msg.contains("300") && msg.contains("10"));
    }

    @Test
    @DisplayName("CAS 抢不到（影响行数 0）→ 2011：并发 merge 的第二个必须被挡住")
    void mergeRejectsWhenCasLoses() throws IOException {
        givenTask(7L, 2, 6);
        service.uploadChunk(7L, UPLOAD_ID, 0, part("AAA"));
        service.uploadChunk(7L, UPLOAD_ID, 1, part("BBB"));
        when(taskMapper.markMerging(UPLOAD_ID)).thenReturn(0);

        assertThatThrownBy(() -> service.merge(7L, UPLOAD_ID))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2011);

        assertNoVideoFile();
    }

    @Test
    @DisplayName("重复 merge → 幂等：返回首次的 url 与 size，不产生第二个文件")
    void mergeIsIdempotent() throws IOException {
        givenTask(7L, 2, 6);
        service.uploadChunk(7L, UPLOAD_ID, 0, part("AAA"));
        service.uploadChunk(7L, UPLOAD_ID, 1, part("BBB"));
        allowCas();

        UploadVO first = service.merge(7L, UPLOAD_ID);

        // 真实链路里 MERGED 与 url 由 markMerged 落库，第二次请求读到的就是它
        ChunkTask merged = givenTask(7L, 2, 6);
        merged.setStatus(ChunkStatus.MERGED.getCode());
        merged.setUrl(first.getUrl());
        UploadVO second = service.merge(7L, UPLOAD_ID);

        assertThat(second.getUrl()).isEqualTo(first.getUrl());
        assertThat(second.getFileName()).isEqualTo(first.getFileName());
        assertThat(second.getSize()).isEqualTo(first.getSize());
        try (Stream<Path> files = Files.walk(videoRoot)) {
            assertThat(files.filter(Files::isRegularFile)).hasSize(1);
        }
    }

    // ==================== 落状态失败的兜底 ====================
    // 这一组防的是「markMerged 的返回值被丢弃」那个洞：
    // 文件已写完、状态没落成，却照样返回 200 —— 用户下次 merge 只会拿到 2011，
    // 而分片目录已经被删、补片也救不回来。

    @Test
    @DisplayName("落状态影响 0 行但任务已是 MERGED → 按幂等返回库里那个 url，并删掉本次写出的孤儿文件")
    void mergeLostStateRaceReturnsFirstResult() throws IOException {
        givenTask(7L, 2, 6);
        service.uploadChunk(7L, UPLOAD_ID, 0, part("AAA"));
        service.uploadChunk(7L, UPLOAD_ID, 1, part("BBB"));
        allowCas();

        // 用一个内存库模拟「落状态没命中，但库里其实已经被另一个请求合并成 MERGED」。
        // 不按「第几次调用」来 stub —— 那样测试会随无关的读库次数变化而漂移，
        // 而「状态被抢占」这件事本身才是要模拟的。
        ChunkTask merged = newTask(7L, 2, 6);
        merged.setStatus(ChunkStatus.MERGED.getCode());
        merged.setUrl("/media/video/2026/10/first.mp4");
        AtomicReference<ChunkTask> db = new AtomicReference<>(currentTask);
        when(taskMapper.selectByUploadId(eq(UPLOAD_ID), any())).thenAnswer(inv -> db.get());
        when(taskMapper.markMerged(anyString(), anyString())).thenAnswer(inv -> {
            db.set(merged);
            return 0;
        });

        UploadVO vo = service.merge(7L, UPLOAD_ID);

        assertThat(vo.getUrl()).isEqualTo("/media/video/2026/10/first.mp4");
        // 本次写出的文件在库里没有对应 url，属于无主文件，必须删掉否则一直占盘
        try (Stream<Path> files = Files.walk(videoRoot)) {
            assertThat(files.filter(Files::isRegularFile)).isEmpty();
        }
        assertThat(chunkDir()).doesNotExist();
    }

    @Test
    @DisplayName("落状态影响 0 行且任务不是 MERGED → 2011，且不留下无主的输出文件")
    void mergeLostStateRaceRejectsWhenNotMerged() throws IOException {
        givenTask(7L, 2, 6);
        service.uploadChunk(7L, UPLOAD_ID, 0, part("AAA"));
        service.uploadChunk(7L, UPLOAD_ID, 1, part("BBB"));
        allowCas();
        when(taskMapper.markMerged(anyString(), anyString())).thenReturn(0);

        assertThatThrownBy(() -> service.merge(7L, UPLOAD_ID))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2011);

        assertNoVideoFile();
        assertNoTmpResidue();
    }

    @Test
    @DisplayName("跨用户 merge → 2009")
    void mergeRejectsOtherOwner() {
        givenTask(8L, 2, 6);

        assertThatThrownBy(() -> service.merge(7L, UPLOAD_ID))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(2009);
    }

    @Test
    @DisplayName("路径全部来自配置：.mp4 只出现在传入的 videoRoot 下，没有硬编码目录")
    void storesOnlyUnderConfiguredRoots() throws IOException {
        givenTask(7L, 1, 3);
        service.uploadChunk(7L, UPLOAD_ID, 0, part("AAA"));
        allowCas();

        service.merge(7L, UPLOAD_ID);

        try (Stream<Path> files = Files.walk(tempDir)) {
            assertThat(files.filter(p -> p.toString().endsWith(".mp4")))
                    .isNotEmpty()
                    .allMatch(p -> p.startsWith(videoRoot));
        }
    }

    // ---------- 辅助 ----------

    private ChunkInitRequest req(String fileName, long fileSize, long chunkSize, int totalChunks) {
        return new ChunkInitRequest("video", fileName, fileSize, chunkSize, totalChunks, null);
    }

    private MultipartFile part(String body) {
        return new MockMultipartFile("file", "0.part", "application/octet-stream", body.getBytes());
    }

    /** givenTask 最近一次交给 mock 的任务，让用例能在后面按它做「状态被抢占」的模拟 */
    private ChunkTask currentTask;

    private ChunkTask givenTask(long userId, int totalChunks, long fileSize) {
        ChunkTask task = newTask(userId, totalChunks, fileSize);
        currentTask = task;
        when(taskMapper.selectByUploadId(eq(UPLOAD_ID), any())).thenReturn(task);
        return task;
    }

    /** 只构造不 stub —— 需要「同一次 merge 里第一次读到 UPLOADING、第二次读到 MERGED」时用 */
    private ChunkTask newTask(long userId, int totalChunks, long fileSize) {
        ChunkTask task = new ChunkTask();
        task.setUploadId(UPLOAD_ID);
        task.setUserId(userId);
        task.setFileName("a.mp4");
        task.setFileSize(fileSize);
        task.setTotalChunks(totalChunks);
        task.setStatus(ChunkStatus.UPLOADING.getCode());
        return task;
    }

    private void allowCas() {
        when(taskMapper.markMerging(UPLOAD_ID)).thenReturn(1);
        when(taskMapper.markMerged(anyString(), anyString())).thenReturn(1);
    }

    private Path chunkDir() {
        return chunkRoot.resolve(UPLOAD_ID);
    }

    private Path stored(UploadVO vo) {
        return videoRoot.resolve(vo.getUrl().replaceFirst("^/media/video/", ""));
    }

    private List<Path> partFiles() throws IOException {
        try (Stream<Path> files = Files.list(chunkDir())) {
            return files.filter(p -> p.getFileName().toString().endsWith(".part")).toList();
        }
    }

    private void assertNoTmpResidue() throws IOException {
        try (Stream<Path> files = Files.walk(tempDir)) {
            assertThat(files.filter(Files::isRegularFile)
                            .map(p -> p.getFileName().toString()))
                    .noneMatch(name -> name.contains(".tmp"));
        }
    }

    private void assertNoVideoFile() throws IOException {
        try (Stream<Path> files = Files.walk(tempDir)) {
            assertThat(files.filter(Files::isRegularFile)
                            .map(p -> p.getFileName().toString()))
                    .noneMatch(name -> name.endsWith(".mp4"));
        }
    }
}
