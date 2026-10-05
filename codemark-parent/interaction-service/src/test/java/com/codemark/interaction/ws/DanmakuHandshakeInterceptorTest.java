package com.codemark.interaction.ws;

import com.codemark.common.utils.JwtUtils;
import com.codemark.interaction.ws.DanmakuHandshakeInterceptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Day19 L1手写：握手期鉴权（ADR-018 决策 A —— 放在服务内而非网关）。
 *
 * <p>Seam：{@link DanmakuHandshakeInterceptor#beforeHandshake}，
 * 观察的是「握手被允许还是被拒」以及 attributes 里有没有绑定身份。</p>
 *
 * <h3>为什么必须在握手期做，而不能等消息来了才做</h3>
 * 连上了再踢是<b>浪费一条连接 + 留一个窗口期</b>：
 * 攻击者可以在被踢之前疯狂发帧占资源，而服务端已经为它分配了会话对象。
 * 握手期拒绝则一个帧都进不来。
 *
 * <h3>为什么匿名能连（契约 3.8）</h3>
 * 契约明确「匿名连接只允许订阅，不允许发送」—— 因为<b>看弹幕是公开的</b>
 * （3.6 在 PublicPaths 白名单里）。所以握手期不是「一律拒绝」，
 * 而是「验签，验不过降级为匿名并打标记」。
 * 把 token 塞进 attributes 供发送侧二次校验，是 STOMP 世界的唯一官方通道 ——
 * 握手与消息是不同线程、不同阶段，ThreadLocal 不会继承过去。
 */
class DanmakuHandshakeInterceptorTest {

    private static final long USER_ID = 7L;
    private static final String SECRET = "chenjialin0712codemarkservice0910";

    private DanmakuHandshakeInterceptor interceptor;
    private ServerHttpRequest request;
    private ServerHttpResponse response;
    private Map<String, Object> attributes;
    private WebSocketHandler handler;
    private HttpHeaders headers;

    @BeforeEach
    void setUp() {
        JwtUtils jwtUtils = new JwtUtils(SECRET, 7200);
        interceptor = new DanmakuHandshakeInterceptor(jwtUtils);
        request = mock(ServerHttpRequest.class);
        response = mock(ServerHttpResponse.class);
        handler = mock(WebSocketHandler.class);
        attributes = new HashMap<>();
        // mock 默认对返回对象返回 null，连 getHeaders() 都是 null。
        // 这里给真实对象：握手鉴权读的就是 headers 与 URI，桩得贴近运行时。
        headers = new HttpHeaders();
        when(request.getHeaders()).thenReturn(headers);
        when(request.getURI()).thenReturn(URI.create("http://localhost:8083/ws/danmaku"));
        when(response.getHeaders()).thenReturn(new HttpHeaders());
    }

    @Test
    @DisplayName("带有效 token → 放行，且 attributes 里绑定了 userId")
    void allowsValidToken() {
        headers.add("Authorization", "Bearer " + new JwtUtils(SECRET, 7200).generateToken(USER_ID));

        boolean allowed = interceptor.beforeHandshake(request, response, handler, attributes);

        assertThat(allowed).isTrue();
        assertThat(attributes.get(DanmakuHandshakeInterceptor.ATTR_USER_ID)).isEqualTo(USER_ID);
    }

    @Test
    @DisplayName("SockJS 降级传输时 token 在 query 上 → 同样放行")
    void allowsTokenFromQueryParam() {
        // SockJS 的降级传输（xhr-streaming / xhr-polling）不能带自定义 header，
        // 所以 token 必须能从 query 读 —— 这是协议限制倒逼代码形状的最好例子。
        String token = new JwtUtils(SECRET, 7200).generateToken(USER_ID);
        when(request.getURI()).thenReturn(
                URI.create("http://localhost:8083/ws/danmaku?token=" + token));

        boolean allowed = interceptor.beforeHandshake(request, response, handler, attributes);

        assertThat(allowed).isTrue();
        assertThat(attributes.get(DanmakuHandshakeInterceptor.ATTR_USER_ID)).isEqualTo(USER_ID);
    }

    @Test
    @DisplayName("query 里没有 token → 降级为匿名（不能因为 query 缺失就报错）")
    void anonymousWhenQueryHasNoToken() {
        when(request.getURI()).thenReturn(URI.create("http://localhost:8083/ws/danmaku?t=12345"));

        interceptor.beforeHandshake(request, response, handler, attributes);

        assertThat(attributes.get(DanmakuHandshakeInterceptor.ATTR_ANONYMOUS)).isEqualTo(Boolean.TRUE);
    }

    @Test
    @DisplayName("token 参数名只是恰好以 token 开头（如 tokenId）不算命中")
    void doesNotMatchPrefixOfParamName() {
        when(request.getURI()).thenReturn(
                URI.create("http://localhost:8083/ws/danmaku?tokenId=abc"));

        interceptor.beforeHandshake(request, response, handler, attributes);

        assertThat(attributes.get(DanmakuHandshakeInterceptor.ATTR_USER_ID)).isNull();
    }

    @Test
    @DisplayName("无 token → 仍放行（匿名可看弹幕），但打上 ANONYMOUS 标记")
    void allowsAnonymousWithMarker() {
        // 契约 3.8：匿名连接只允许订阅，不允许发送。
        // 若这里直接拒绝，公开的弹幕列表就没法实时更新了。
        boolean allowed = interceptor.beforeHandshake(request, response, handler, attributes);

        assertThat(allowed).isTrue();
        assertThat(attributes.get(DanmakuHandshakeInterceptor.ATTR_ANONYMOUS)).isEqualTo(Boolean.TRUE);
        assertThat(attributes.get(DanmakuHandshakeInterceptor.ATTR_USER_ID)).isNull();
    }

    @Test
    @DisplayName("token 过期 → 降级为匿名而不是抛错（不因为一个人过期让整个连接挂掉）")
    void expiredTokenDegradesToAnonymous() {
        // 过期 token 是「这个人没登录成功」，不是「服务出故障」。
        // 拒绝握手反而会让他连历史弹幕都拉不到。
        String expired = new JwtUtils(SECRET, 7200).generateToken(USER_ID, List.of("user"), -60);
        headers.add("Authorization", "Bearer " + expired);

        boolean allowed = interceptor.beforeHandshake(request, response, handler, attributes);

        assertThat(allowed).isTrue();
        assertThat(attributes.get(DanmakuHandshakeInterceptor.ATTR_ANONYMOUS)).isEqualTo(Boolean.TRUE);
    }

    @Test
    @DisplayName("伪造的 token → 降级为匿名，绝不绑定 userId")
    void forgedTokenNeverBindsUserId() {
        headers.add("Authorization", "Bearer forged.token.value");

        boolean allowed = interceptor.beforeHandshake(request, response, handler, attributes);

        assertThat(allowed).isTrue();
        assertThat(attributes.get(DanmakuHandshakeInterceptor.ATTR_USER_ID)).isNull();
        assertThat(attributes.get(DanmakuHandshakeInterceptor.ATTR_ANONYMOUS)).isEqualTo(Boolean.TRUE);
    }

    @Test
    @DisplayName("不带 Bearer 前缀的 Authorization 头不当作 token")
    void ignoresMalformedHeader() {
        // "Basic xxx" 或直接一串裸 token 都不该被当成合法凭证。
        // 宽松接受会让任何非 Bearer 认证方式变成绕过口。
        headers.add("Authorization", "Basic dXNlcjpwYXNz");

        interceptor.beforeHandshake(request, response, handler, attributes);

        assertThat(attributes.get(DanmakuHandshakeInterceptor.ATTR_USER_ID)).isNull();
    }

    @Test
    @DisplayName("attributes 里有清理标记 —— 内存泄漏与僵尸连接的防线")
    void marksSessionForCleanup() {
        interceptor.beforeHandshake(request, response, handler, attributes);

        // afterSessionEstablished 里靠这个标记登记连接，关闭时才能反查userId 清理。
        // 少了它就只关连接不清映射，服务端的连接表一直涨。
        assertThat(attributes).containsKey(DanmakuHandshakeInterceptor.ATTR_SESSION_TRACKED);
    }

}