package com.codemark.common.auth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 公开路径单一事实源的测试。
 *
 * <p>PublicPaths 同时驱动网关放行和服务内拦截器放行，这里判错一处就是两处 401/裸奔，
 * 所以规则清单的每类形态都要有存在性验证。</p>
 */
class PublicPathsTest {

    @Test
    @DisplayName("登录注册任意方法公开")
    void auth_paths_are_public_for_any_method() {
        assertThat(PublicPaths.isPublic("POST", "/api/user/register")).isTrue();
        assertThat(PublicPaths.isPublic("POST", "/api/user/login")).isTrue();
        assertThat(PublicPaths.isPublic("GET", "/api/user/check")).isTrue();
    }

    @Test
    @DisplayName("内容只读接口限定 GET：GET 公开，POST 同路径不公开")
    void content_read_paths_are_get_only() {
        assertThat(PublicPaths.isPublic("GET", "/api/content/contents")).isTrue();
        assertThat(PublicPaths.isPublic("GET", "/api/content/contents/9527")).isTrue();
        assertThat(PublicPaths.isPublic("GET", "/api/content/tags")).isTrue();

        assertThat(PublicPaths.isPublic("POST", "/api/content/contents")).isFalse();
        assertThat(PublicPaths.isPublic("DELETE", "/api/content/contents/9527")).isFalse();
    }

    @Test
    @DisplayName("互动只读接口限定 GET")
    void interaction_read_paths_are_get_only() {
        assertThat(PublicPaths.isPublic("GET", "/api/interaction/comments")).isTrue();
        assertThat(PublicPaths.isPublic("GET", "/api/interaction/danmaku")).isTrue();
        assertThat(PublicPaths.isPublic("POST", "/api/interaction/comments")).isFalse();
    }

    @Test
    @DisplayName("内部接口整段公开，且 Ant 通配生效")
    void internal_paths_are_public() {
        assertThat(PublicPaths.isPublic("GET", "/internal/users/42/roles")).isTrue();
        assertThat(PublicPaths.isPublic("POST", "/internal/anything")).isTrue();
    }

    @Test
    @DisplayName("1.9 个人主页内容列表：GET 公开，POST 同路径不公开")
    void user_contents_is_get_only() {
        assertThat(PublicPaths.isPublic("GET", "/api/user/contents")).isTrue();
        assertThat(PublicPaths.isPublic("POST", "/api/user/contents")).isFalse();
    }

    @Test
    @DisplayName("契约 3.8 弹幕 WebSocket：握手与 SockJS 子路径都放行（鉴权在服务内）")
    void danmaku_websocket_paths_are_public() {
        assertThat(PublicPaths.isPublic("GET", "/ws/danmaku")).isTrue();
        assertThat(PublicPaths.isPublic("GET", "/ws/danmaku/websocket")).isTrue();
        assertThat(PublicPaths.isPublic("GET", "/ws/danmaku/info")).isTrue();
        assertThat(PublicPaths.isPublic("POST", "/ws/danmaku/xhr_streaming")).isTrue();
    }

    @Test
    @DisplayName("受保护路径不放行")
    void protected_paths_are_not_public() {
        assertThat(PublicPaths.isPublic("GET", "/api/user/me")).isFalse();
        assertThat(PublicPaths.isPublic("POST", "/api/content/tags")).isFalse();
        assertThat(PublicPaths.isPublic("GET", "/api/admin/users")).isFalse();
    }

    @Test
    @DisplayName("路径穿越后不再匹配公开规则：规范化是判定的一部分")
    void traversal_does_not_match() {
        // 不规范化的话 /api/user/login/../admin/audit 会以 /api/user/login/** 形态误匹配
        assertThat(PublicPaths.isPublic("GET", "/api/user/login/../admin/audit")).isFalse();
        assertThat(PublicPaths.isPublic("GET", "/api/content/contents/1/../admin/audit")).isFalse();
    }

    @Test
    @DisplayName("尾随斜杠与 null/空路径")
    void edge_cases() {
        assertThat(PublicPaths.isPublic("GET", "/api/content/tags/")).isTrue();
        assertThat(PublicPaths.isPublic("GET", null)).isFalse();
        assertThat(PublicPaths.isPublic("GET", "")).isFalse();
    }
}
