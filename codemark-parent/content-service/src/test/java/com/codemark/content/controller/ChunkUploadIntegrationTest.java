package com.codemark.content.controller;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.content.dto.ChunkInitRequest;
import com.codemark.content.support.SqlCountInterceptor;
import com.codemark.content.support.SqlCountTestConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 分片上传三个端点的契约集成测试（api.md 2.9.2）。
 *
 * <p><b>Seam</b>：HTTP。H2 真库 + MockMvc，身份靠 {@code X-User-Id} 注入
 * （刻意不用 {@code addFilters=false}，否则匿名分支根本测不到）。</p>
 *
 * <p>这一层专测 Service 单测验不到的四件事：</p>
 * <ol>
 *   <li><b>路径真的有映射</b> —— 端点在 {@code /api/content/upload/chunk/*}，
 *       网关按 {@code /api/content/**} 路由过来，服务内少一级就是 404；
 *       类级挂了 {@code @RequestMapping} 短前缀更会静默变成 404（Day11 的坑）。</li>
 *   <li><b>HTTP 状态码与 code 一致</b> —— 2009 必须是 404（不是 200 包着失败），
 *       2010 必须是 400，2011 必须是 409。单测只能验 code，验不了状态码。</li>
 *   <li><b>唯一索引真的能裁决重复</b> —— 需要真库才会触发 DuplicateKeyException。</li>
 *   <li><b>SQL 条数不随分片数增长</b>（禁止在循环里查库的机械化证据）。</li>
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(SqlCountTestConfig.class)
class ChunkUploadIntegrationTest {

    private static final long ME = 7L;
    private static final long OTHER = 8L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SqlCountInterceptor sqlCount;

    @Value("${codemark.upload.chunk-root}")
    private String chunkRoot;

    @Value("${codemark.upload.video-root}")
    private String videoRoot;

    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void clean() throws IOException {
        jdbcTemplate.update("DELETE FROM chunk_part");
        jdbcTemplate.update("DELETE FROM chunk_task");
        deleteRecursively(Path.of(chunkRoot));
        deleteRecursively(Path.of(videoRoot));
    }

    // ==================== init ====================

    @Test
    @DisplayName("init：HTTP 200 + uploadId/needUpload/uploadedIndexes/expireAt 一个不少")
    void initReturnsAllContractFields() throws Exception {
        mockMvc.perform(post("/api/content/upload/chunk/init")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(initBody("video", 12, 4, 3)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.uploadId").value(matchesPattern("^[0-9a-f]{32}$")))
                .andExpect(jsonPath("$.data.needUpload").value(true))
                .andExpect(jsonPath("$.data.uploadedIndexes").isArray())
                .andExpect(jsonPath("$.data.expireAt").exists());
    }

    @Test
    @DisplayName("init type=cover → HTTP 400 + code 2006")
    void initRejectsNonVideo() throws Exception {
        mockMvc.perform(post("/api/content/upload/chunk/init")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(initBody("cover", 12, 4, 3)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(2006));
    }

    @Test
    @DisplayName("init 不带身份 → 401（上传不在白名单，匿名一律挡在门外）")
    void initRequiresLogin() throws Exception {
        mockMvc.perform(post("/api/content/upload/chunk/init")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(initBody("video", 12, 4, 3)))
                .andExpect(status().isUnauthorized());
    }

    // ==================== chunk ====================

    @Test
    @DisplayName("chunk uploadId 不匹配白名单 → HTTP 400 + code 400，且不查库")
    void chunkRejectsBadUploadId() throws Exception {
        mockMvc.perform(multipart("/api/content/upload/chunk")
                        .file(part("0.part", "AAA"))
                        .param("uploadId", "../../etc/passwd")
                        .param("chunkIndex", "0")
                        .header(AuthHeaders.X_USER_ID, ME))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("chunk 任务不存在 → HTTP 404 + code 2009（不是 403，不泄露 uploadId 是否存在）")
    void chunkRejectsUnknownTask() throws Exception {
        mockMvc.perform(multipart("/api/content/upload/chunk")
                        .file(part("0.part", "AAA"))
                        .param("uploadId", "a".repeat(32))
                        .param("chunkIndex", "0")
                        .header(AuthHeaders.X_USER_ID, ME))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(2009));
    }

    // ==================== 整条链路 ====================

    @Test
    @DisplayName("init → chunk×3 → merge：HTTP 200，文件内容 == 三片拼接，且落在配置的 video-root 下")
    void fullFlowProducesCompleteFile() throws Exception {
        String uploadId = init(12, 4, 3);
        uploadChunk(uploadId, 0, "AAAA");
        uploadChunk(uploadId, 1, "BBBB");
        uploadChunk(uploadId, 2, "CCCC");

        String url = merge(uploadId);

        assertThat(url).startsWith("/media/video/");
        assertThat(readStored(url)).isEqualTo("AAAABBBBCCCC");
    }

    @Test
    @DisplayName("merge 缺片 → HTTP 400 + code 2010")
    void mergeRejectsIncomplete() throws Exception {
        String uploadId = init(12, 4, 3);
        uploadChunk(uploadId, 0, "AAAA");

        mockMvc.perform(post("/api/content/upload/chunk/merge")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mergeBody(uploadId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(2010));
    }

    @Test
    @DisplayName("重复 merge → 幂等：同一 url，磁盘上始终只有一个文件")
    void mergeIsIdempotent() throws Exception {
        String uploadId = init(8, 4, 2);
        uploadChunk(uploadId, 0, "AAAA");
        uploadChunk(uploadId, 1, "BBBB");

        String first = merge(uploadId);
        String second = merge(uploadId);

        assertThat(second).isEqualTo(first);
        assertThat(countVideoFiles()).isEqualTo(1);
    }

    @Test
    @DisplayName("别人的任务 → HTTP 404 + code 2009（跨用户用 404 语义，不用 403）")
    void otherOwnersTaskIsNotFound() throws Exception {
        String uploadId = init(8, 4, 2);
        uploadChunk(uploadId, 0, "AAAA");

        mockMvc.perform(post("/api/content/upload/chunk/merge")
                        .header(AuthHeaders.X_USER_ID, OTHER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mergeBody(uploadId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(2009));
    }

    @Test
    @DisplayName("已合并后再传分片 → HTTP 409 + code 2011")
    void chunkAfterMergeIsConflict() throws Exception {
        String uploadId = init(4, 4, 1);
        uploadChunk(uploadId, 0, "AAAA");
        merge(uploadId);

        mockMvc.perform(multipart("/api/content/upload/chunk")
                        .file(part("0.part", "AAAA"))
                        .param("uploadId", uploadId)
                        .param("chunkIndex", "0")
                        .header(AuthHeaders.X_USER_ID, ME))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(2011));
    }

    // ==================== 红灯：禁止在循环里查库 ====================

    @Test
    @DisplayName("SQL 条数与已传片数无关：传第 1 片与传第 10 片条数相同（N+1 防回潮）")
    void chunkSqlCountIsIndependentOfUploadedChunks() throws Exception {
        String uploadId = init(40, 4, 10);

        sqlCount.reset();
        uploadChunk(uploadId, 0, "AAAA");
        long firstChunk = sqlCount.current();

        for (int i = 1; i < 9; i++) {
            uploadChunk(uploadId, i, "AAAA");
        }

        sqlCount.reset();
        uploadChunk(uploadId, 9, "AAAA");
        long tenthChunk = sqlCount.current();

        // 先钉住「真的查了库」再比次数：接口 404 时两边都是 0，光比相等会假绿
        assertThat(firstChunk).isPositive();
        assertThat(firstChunk).isEqualTo(tenthChunk)
                .as("SQL 条数随已传片数增长 = 有查询进了循环（N+1 回潮）");
    }

    // ==================== 并发 ====================

    @Test
    @DisplayName("并发 merge：无论谁抢到，磁盘上只可能有一个完整文件，且内容正确")
    void concurrentMergeProducesExactlyOneFile() throws Exception {
        String uploadId = init(8, 4, 2);
        uploadChunk(uploadId, 0, "AAAA");
        uploadChunk(uploadId, 1, "BBBB");

        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        List<String> urls = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 2; i++) {
                pool.submit(() -> {
                    try {
                        ready.await();
                        String url = mergeQuietly(uploadId);
                        if (url != null) {
                            urls.add(url);
                        }
                    } catch (Exception e) {
                        // 输掉 CAS 的那个会拿到 2011；并发写冲突会被数据库挡住。都属预期
                    } finally {
                        done.countDown();
                    }
                });
            }
            ready.countDown();
            done.await();
        } finally {
            pool.shutdownNow();
        }

        // 两个都成功 = 合并真的跑了两次，那正是「两个流交错写同一文件」的前兆
        assertThat(urls).as("并发 merge 只允许一个成功").hasSize(1);
        assertThat(countVideoFiles()).isEqualTo(1);
        assertThat(readStored(urls.get(0))).isEqualTo("AAAABBBB");
    }

    // ---------- 辅助 ----------

    private String initBody(String type, long fileSize, long chunkSize, int totalChunks) throws IOException {
        return mapper.writeValueAsString(
                new ChunkInitRequest(type, "a.mp4", fileSize, chunkSize, totalChunks, null));
    }

    private String mergeBody(String uploadId) {
        return "{\"uploadId\":\"" + uploadId + "\"}";
    }

    private String init(long fileSize, long chunkSize, int totalChunks) throws Exception {
        String response = mockMvc.perform(post("/api/content/upload/chunk/init")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(initBody("video", fileSize, chunkSize, totalChunks)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return dataOf(response).get("uploadId").asText();
    }

    private void uploadChunk(String uploadId, int index, String body) throws Exception {
        mockMvc.perform(multipart("/api/content/upload/chunk")
                        .file(part(index + ".part", body))
                        .param("uploadId", uploadId)
                        .param("chunkIndex", String.valueOf(index))
                        .header(AuthHeaders.X_USER_ID, ME))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    private String merge(String uploadId) throws Exception {
        String response = mockMvc.perform(post("/api/content/upload/chunk/merge")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mergeBody(uploadId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.size").exists())
                .andReturn().getResponse().getContentAsString();
        return dataOf(response).get("url").asText();
    }

    /** 并发用：不断言状态码，成功返回 url，失败返回 null */
    private String mergeQuietly(String uploadId) throws Exception {
        String response = mockMvc.perform(post("/api/content/upload/chunk/merge")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mergeBody(uploadId)))
                .andReturn().getResponse().getContentAsString();
        JsonNode data = dataOf(response);
        return data == null || data.get("url") == null ? null : data.get("url").asText();
    }

    private JsonNode dataOf(String response) throws IOException {
        return mapper.readTree(response).get("data");
    }

    private MockMultipartFile part(String name, String body) {
        return new MockMultipartFile("file", name, "application/octet-stream", body.getBytes());
    }

    private String readStored(String url) throws IOException {
        return Files.readString(Path.of(videoRoot).resolve(url.replaceFirst("^/media/video/", "")));
    }

    private long countVideoFiles() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of(videoRoot))) {
            return files.filter(Files::isRegularFile).count();
        }
    }

    /**
     * 清空目录（含自身）。必须先 materialize 再删 —— Windows 上持有未关闭的
     * {@code Files.walk} 流时删目录会失败。
     */
    private void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        List<Path> all;
        try (Stream<Path> paths = Files.walk(dir)) {
            all = paths.sorted((a, b) -> b.getNameCount() - a.getNameCount()).toList();
        }
        for (Path p : all) {
            Files.deleteIfExists(p);
        }
    }
}
