package com.codemark.interaction.kafka;

import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.result.Result;
import com.codemark.interaction.dto.DanmakuVO;
import com.codemark.interaction.messaging.KafkaEventPublisher;
import com.codemark.interaction.ws.DanmakuBroadcaster;
import com.jayway.jsonpath.JsonPath;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Day31 绿灯基线：开关默认关闭，发弹幕行为与 Day19 完全一致（B1）。
 * 实现双分支后这条必须保持绿。
 */
@SpringBootTest
@AutoConfigureMockMvc
class DanmakuSyncDefaultGuardTest {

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

    @MockBean
    private KafkaEventPublisher eventPublisher;

    @BeforeEach
    void clean() {
        jdbcTemplate.update("DELETE FROM danmaku WHERE content_id = ?", CONTENT_ID);
        lenient().when(contentFeignClient.contentExists(anyLong()))
                .thenReturn(Result.success(Boolean.TRUE));
    }

    @Test
    @DisplayName("B1：默认配置下同步落库，返回库里的雪花 id，且完全不碰生产者")
    void defaultSendStoresRow() throws Exception {
        MvcResult response = mockMvc.perform(post("/api/interaction/danmaku")
                        .with(trustedUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"contentId":700,"text":"同步弹幕","playTime":12.35}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").isNotEmpty())
                .andExpect(jsonPath("$.data.color").value("#FFFFFF"))
                .andReturn();

        assertThat(rowCount()).isEqualTo(1);
        verify(danmakuBroadcaster).broadcast(any(DanmakuVO.class));
        verify(eventPublisher, never()).publish(anyString(), anyString(), any());

        Long storedId = jdbcTemplate.queryForObject(
                "SELECT id FROM danmaku WHERE content_id = ?", Long.class, CONTENT_ID);
        String responseId = JsonPath.read(response.getResponse().getContentAsString(), "$.data.id");
        assertThat(responseId).isEqualTo(String.valueOf(storedId));
    }

    private RequestPostProcessor trustedUser() {
        return request -> {
            request.addHeader("X-User-Id", String.valueOf(USER_ID));
            return request;
        };
    }

    private long rowCount() {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM danmaku WHERE content_id = ?", Long.class, CONTENT_ID);
        return count == null ? 0L : count;
    }
}
