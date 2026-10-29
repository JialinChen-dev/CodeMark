package com.codemark.interaction.kafka;

import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.result.Result;
import com.codemark.interaction.config.KafkaTopicConfig;
import com.codemark.interaction.dto.DanmakuVO;
import com.codemark.interaction.messaging.DanmakuEvent;
import com.codemark.interaction.messaging.KafkaEventPublisher;
import com.codemark.interaction.ws.DanmakuBroadcaster;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Day31 红灯：开关打开后只发消息、不落库（B2/B3）。
 * 当前红灯原因：没有任何代码读取 codemark.kafka.enabled，send 仍直接 insert。
 * ⚠️ 实现落地时需给生产者提供成功桩，否则 Q2 的同步回退会写库，红灯原因会变。
 */
@SpringBootTest(properties = "codemark.kafka.enabled=true")
@AutoConfigureMockMvc
class DanmakuAsyncSwitchRedTest {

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
        @DisplayName("B2：开关打开后发弹幕不写 danmaku 表，只投递一条事件且 id == msgId")
        void asyncSendDoesNotInsert() throws Exception {
                ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);

                MvcResult response = mockMvc.perform(post("/api/interaction/danmaku")
                                .with(trustedUser())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                                {"contentId":700,"text":"异步弹幕","playTime":12.35}"""))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.id").isNotEmpty())
                                .andExpect(jsonPath("$.data.text").value("异步弹幕"))
                                .andReturn();

                assertThat(rowCount()).isZero();
                verify(danmakuBroadcaster).broadcast(any(DanmakuVO.class));
                verify(eventPublisher).publish(eq(KafkaTopicConfig.TOPIC_DANMAKU),
                                eq(String.valueOf(CONTENT_ID)), payload.capture());

                DanmakuEvent event = (DanmakuEvent) payload.getValue();
                assertThat(event.msgId()).isNotNull();
                assertThat(event.contentId()).isEqualTo(CONTENT_ID);
                assertThat(event.version()).isEqualTo(DanmakuEvent.CURRENT_VERSION);
                String responseId = JsonPath.read(response.getResponse().getContentAsString(), "$.data.id");
                assertThat(responseId).as("VO.id 必须等于消息 msgId，否则前端按 id 去重会失效")
                                .isEqualTo(String.valueOf(event.msgId()));
        }

        @Test
        @DisplayName("T5 回归：非法文本在发消息之前就被拦下（开关不影响校验顺序）")
        void invalidTextRejectedBeforePublish() throws Exception {
                mockMvc.perform(post("/api/interaction/danmaku")
                                .with(trustedUser())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                                {"contentId":700,"text":"%s","playTime":1.00}"""
                                                .formatted("字".repeat(65))))
                                .andExpect(status().isBadRequest());

                assertThat(rowCount()).isZero();
                verify(danmakuBroadcaster, never()).broadcast(any(DanmakuVO.class));
                verify(eventPublisher, never()).publish(anyString(), anyString(), any());
        }

        @Test
        @DisplayName("T5 回归：内容不存在时在发消息之前就返回 2001")
        void missingContentRejectedBeforePublish() throws Exception {
                when(contentFeignClient.contentExists(CONTENT_ID)).thenReturn(Result.success(Boolean.FALSE));

                mockMvc.perform(post("/api/interaction/danmaku")
                                .with(trustedUser())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                                {"contentId":700,"text":"幽灵弹幕","playTime":1.00}"""))
                                .andExpect(status().isNotFound());

                assertThat(rowCount()).isZero();
                verify(danmakuBroadcaster, never()).broadcast(any(DanmakuVO.class));
                verify(eventPublisher, never()).publish(anyString(), anyString(), any());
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
