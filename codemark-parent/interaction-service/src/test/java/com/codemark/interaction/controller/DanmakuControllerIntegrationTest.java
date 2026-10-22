package com.codemark.interaction.controller;

import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.result.Result;
import com.codemark.interaction.dto.DanmakuVO;
import com.codemark.interaction.ws.DanmakuBroadcaster;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 契约 3.6 / 3.7 的 HTTP 边界测试。
 *
 * <p>Seam：HTTP 接口。H2 真表 + MockMvc，身份走网关可信头 + 真实拦截器链路。</p>
 *
 * <p>这一层专门守两条<b>方向相反</b>的鉴权规则，两者必须同时成立：</p>
 * <ul>
 *   <li><b>GET 匿名必须能过</b>（契约 0.4 白名单第 12 条）——
 *       看弹幕是公开行为，挡了等于整个视频页没弹幕</li>
 *   <li><b>POST 匿名必须被拒</b>（契约 3.7「禁止匿名发弹幕」）——
 *       否则任何游客都能刷屏</li>
 * </ul>
 * <p>只测其中一条都会漏：把两条都放行（白名单写成 method=null），
 * 或者都拦住（白名单根本没这条规则），都只差一半。
 */
@SpringBootTest
@AutoConfigureMockMvc
class DanmakuControllerIntegrationTest {

    private static final long CONTENT_ID = 700L;
    private static final long USER_ID = 7L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private ContentFeignClient contentFeignClient;

    @MockBean
    private DanmakuBroadcaster danmakuBroadcaster;

    @BeforeEach
    void clean() {
        jdbcTemplate.update("DELETE FROM danmaku WHERE content_id = ?", CONTENT_ID);
        // 契约 3.6 / 3.7 的 2001：弹幕挂在真实内容上，所以每次都要问 content-service
        // 「这个视频有没有」。默认「有」，专门测不存在的那条才改这个桩。
        lenient().when(contentFeignClient.contentExists(anyLong()))
                .thenReturn(Result.success(Boolean.TRUE));
    }

    @Test
    @DisplayName("契约 3.6 + 2001：内容不存在 → 404，不返回空数组")
    void contentMissingReturnsNotFound() throws Exception {
        when(contentFeignClient.contentExists(CONTENT_ID)).thenReturn(Result.success(Boolean.FALSE));

        mockMvc.perform(get("/api/interaction/danmaku")
                        .param("contentId", String.valueOf(CONTENT_ID)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(2001));
    }

    @Test
    @DisplayName("契约 3.7 + 2001：向不存在的视频发弹幕 → 404，不落库")
    void sendToMissingContentRejected() throws Exception {
        when(contentFeignClient.contentExists(CONTENT_ID)).thenReturn(Result.success(Boolean.FALSE));

        mockMvc.perform(post("/api/interaction/danmaku")
                        .with(trustedUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"contentId":700,"text":"幽灵弹幕","playTime":1.00}"""))
                .andExpect(status().isNotFound());

        org.assertj.core.api.Assertions.assertThat(rowCount()).isZero();
    }

    @Test
    @DisplayName("契约 3.6：匿名可拉历史弹幕（白名单第 12 条，GET 公开）")
    void anonymousCanReadHistory() throws Exception {
        seed(1L, "10.00", "第一条");
        seed(2L, "20.50", "第二条");

        mockMvc.perform(get("/api/interaction/danmaku")
                        .param("contentId", String.valueOf(CONTENT_ID))
                        .param("start", "0")
                        .param("end", "60"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].text").value("第一条"));
    }

    @Test
    @DisplayName("契约 3.6：start/end 缺省时也能查（不报错、不返回全表之外的东西）")
    void defaultsWhenRangeOmitted() throws Exception {
        seed(1L, "10.00", "在区间内");

        mockMvc.perform(get("/api/interaction/danmaku")
                        .param("contentId", String.valueOf(CONTENT_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    @DisplayName("契约 3.7：未登录发弹幕 → 401，且不落库")
    void anonymousCannotSend() throws Exception {
        mockMvc.perform(post("/api/interaction/danmaku")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"contentId":700,"text":"匿名弹幕","playTime":12.35}"""))
                .andExpect(status().isUnauthorized());

        org.assertj.core.api.Assertions.assertThat(rowCount()).isZero();
    }

    @Test
    @DisplayName("契约 3.7：登录后发弹幕 → 落库且 userId 取自会话")
    void loggedInSendStoresRow() throws Exception {
        mockMvc.perform(post("/api/interaction/danmaku")
                        .with(trustedUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"contentId":700,"text":"前方高能","playTime":12.35}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.text").value("前方高能"))
                .andExpect(jsonPath("$.data.color").value("#FFFFFF"))
                .andExpect(jsonPath("$.data.mode").value(1));

        // userId 必须来自会话（可信头），不是请求体
        Long storedUserId = jdbcTemplate.queryForObject(
                "SELECT user_id FROM danmaku WHERE content_id = ?", Long.class, CONTENT_ID);
        org.assertj.core.api.Assertions.assertThat(storedUserId).isEqualTo(USER_ID);

        // 契约 3.8：REST 发送也必须广播，否则订阅者只有自己刷新才能看到这条
        org.mockito.Mockito.verify(danmakuBroadcaster)
                .broadcast(org.mockito.ArgumentMatchers.any(DanmakuVO.class));
    }

    @Test
    @DisplayName("契约 3.7 + 3005：文本超 64 字符 → 400，且不落库")
    void tooLongTextRejected() throws Exception {
        mockMvc.perform(post("/api/interaction/danmaku")
                        .with(trustedUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"contentId":700,"text":"%s","playTime":1.00}"""
                                .formatted("字".repeat(65))))
                .andExpect(status().isBadRequest());

        org.assertj.core.api.Assertions.assertThat(rowCount()).isZero();
    }

    @Test
    @DisplayName("契约 3.7：contentId 缺失 → 400，不落库")
    void missingContentIdRejected() throws Exception {
        mockMvc.perform(post("/api/interaction/danmaku")
                        .with(trustedUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"text":"无内容ID","playTime":1.00}"""))
                .andExpect(status().isBadRequest());
    }

    /**
     * 模拟网关验签后注入可信头。服务内拦截器只认它，不解析 token ——
     * 那是网关那道门的职责（见 {@code UserContextInterceptor} 的信任模型）。
     */
    private RequestPostProcessor trustedUser() {
        return request -> {
            request.addHeader("X-User-Id", String.valueOf(USER_ID));
            return request;
        };
    }

    /** 库里这个视频的弹幕行数。断言「副作用没发生」统一走它。 */
    private long rowCount() {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM danmaku WHERE content_id = ?", Long.class, CONTENT_ID);
        return count == null ? 0L : count;
    }

    private void seed(long id, String playTime, String text) {
        jdbcTemplate.update("INSERT INTO danmaku (id, content_id, user_id, text, play_time, color, mode, "
                        + "created_at, updated_at) VALUES (?, ?, 1, ?, ?, '#FFFFFF', 1, "
                        + "'2026-10-05 10:00:00', '2026-10-05 10:00:00')",
                id, CONTENT_ID, text, new BigDecimal(playTime));
    }
}