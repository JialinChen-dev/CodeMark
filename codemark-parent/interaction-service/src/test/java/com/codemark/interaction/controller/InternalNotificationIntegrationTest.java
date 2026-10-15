package com.codemark.interaction.controller;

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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 跨服务创建通知的端点（契约 3.9，Spec 轴 review 的 P0-1）。
 *
 * <p>Seam：HTTP 接口 {@code POST /internal/notifications}。</p>
 *
 * <h3>🔴 这是今天最隐蔽的一个缺口</h3>
 * <p>{@code InteractionFeignClient.createNotification} 从 Day24 就声明好了，
 * 而 interaction-service 上<b>没有这个端点</b>。于是<b>每一条审核通知都发不出去</b>，
 * 作者永远不知道自己过了还是被驳回。</p>
 *
 * <p><b>它为什么一路全绿</b>（这一条值得记住）：</p>
 * <ol>
 *   <li>调用方 {@code ContentReviewServiceImpl.notifyAuthor} 整段 catch 住所有异常，
 *       失败只 {@code log.warn}。这个决定<b>是对的</b>：
 *       状态变更已经提交，回滚不了，也不该让管理员看到 500；</li>
 *   <li>所以 Feign 404 被静默吞掉，日志里只有一行 warn（没人看）；</li>
 *   <li>而 content-service 的单测全部 {@code @MockBean} 掉 FeignClient ——
 *       <b>mock 的东西根本不发请求</b>，404 永远不会发生。</li>
 * </ol>
 *
 * <p><b>可复用的判据</b>：只要跨服务调用被 mock，且调用侧有 fail-open 的 try-catch，
 * 那么「被调方端点存不存在」就<b>没有任何测试会验</b>。
 * 要抓它，必须有一条打真 HTTP 的测试，
 * 而且必须在<b>被调方</b>这边（不是调用方）。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class InternalNotificationIntegrationTest {

    private static final long RECEIVER = 7L;
    private static final long ACTOR = 99L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private com.codemark.common.feign.UserFeignClient userFeignClient;

    @BeforeEach
    void clean() {
        jdbcTemplate.update("DELETE FROM notification");
    }

    @Test
    @DisplayName("🔴 端点存在：POST /internal/notifications 返回 200")
    void endpointExists() throws Exception {
        mockMvc.perform(post("/internal/notifications")
                        .param("receiverId", String.valueOf(RECEIVER))
                        .param("relatedId", "500")
                        .param("type", "4")
                        .param("content", "你的内容《跨服务验证稿》被下架：涉嫌抄袭")
                        .param("actorId", String.valueOf(ACTOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    /**
     * 🔴 actorId 必须真的落库，且<b>等于调用方传进来的管理员 id</b>。
     *
     * <p>这条是「actorId 铁律」的最后一环：前面三层
     * （Feign 声明 / 调用方传 operatorId / 通知表唯一索引含 actor_id）
     * 都在，但<b>接收端</b>如果把它写错或忽略，整条链路的幂等性就没了。</p>
     */
    @Test
    @DisplayName("🔴 actorId 与 relatedId 都按传入值落库（不置 0、不交换）")
    void storesActorAndRelatedAsGiven() throws Exception {
        mockMvc.perform(post("/internal/notifications")
                        .param("receiverId", String.valueOf(RECEIVER))
                        .param("relatedId", "500")
                        .param("type", "4")
                        .param("content", "审核通知")
                        .param("actorId", String.valueOf(ACTOR)))
                .andExpect(status().isOk());

        var row = jdbcTemplate.queryForMap(
                "SELECT receiver_id, actor_id, related_id, type FROM notification WHERE receiver_id = ?",
                RECEIVER);
        org.assertj.core.api.Assertions.assertThat(((Number) row.get("ACTOR_ID")).longValue())
                .as("actorId=0 会让通知变成「系统通知」，且与 actorId=99 的审核通知去重成一条")
                .isEqualTo(ACTOR);
        org.assertj.core.api.Assertions.assertThat(((Number) row.get("RELATED_ID")).longValue())
                .isEqualTo(500L);
        org.assertj.core.api.Assertions.assertThat(((Number) row.get("TYPE")).intValue())
                .isEqualTo(4);
    }

    /**
     * ⚠️ 幂等：同一个人对同一条内容发两次同类通知，只留一行。
     *
     * <p>这是唯一索引在<b>真实 HTTP 路径上</b>的证明。
     * 单测里 mock 掉 mapper 时唯一索引根本不参与，
     * 所以「并发下会不会留两行」这件事只有真库能答。</p>
     */
    @Test
    @DisplayName("🟢 重复发同一条通知 → 200 且只留一行（幂等，不报错）")
    void duplicateNotificationIsIdempotent() throws Exception {
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/internal/notifications")
                            .param("receiverId", String.valueOf(RECEIVER))
                            .param("relatedId", "500")
                            .param("type", "4")
                            .param("content", "审核通知")
                            .param("actorId", String.valueOf(ACTOR)))
                    .andExpect(status().isOk());
        }

        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE receiver_id = ?", Integer.class, RECEIVER);
        org.assertj.core.api.Assertions.assertThat(n)
                .as("唯一索引 (receiver_id, type, related_id, actor_id) 应该挡掉第二行")
                .isEqualTo(1);
    }

    /**
     * ⚠️ receiverId 与 actorId 相同时<b>不产生</b>通知。
     *
     * <p>「自己操作自己不通知」是通知系统的通用规则。
     * 而审核场景下它是个陷阱：如果 actorId 填成作者，
     * 这里会 early return，通知被<b>静默丢弃</b>且不打日志。</p>
     */
    @Test
    @DisplayName("🟢 receiverId == actorId → 不产生通知（自己操作自己）")
    void selfActionProducesNothing() throws Exception {
        mockMvc.perform(post("/internal/notifications")
                        .param("receiverId", String.valueOf(RECEIVER))
                        .param("relatedId", "500")
                        .param("type", "4")
                        .param("content", "审核通知")
                        .param("actorId", String.valueOf(RECEIVER)))
                .andExpect(status().isOk());

        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification", Integer.class);
        org.assertj.core.api.Assertions.assertThat(n).isZero();
    }
}
