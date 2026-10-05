package com.codemark.interaction.ws;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.utils.JwtUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 弹幕 WebSocket 的握手期鉴权（Day19 L1，ADR-018 决策 A）。
 *
 * <h3>为什么放在服务内而不是网关</h3>
 * 网关是 WebFlux 变体，<b>能</b>代理 WebSocket（不能的是 WebMVC 变体），本项目没配
 * {@code /ws/**} 路由只是「没配」而非「做不到」。但走网关要额外付四类坑的代价：
 * {@code uri} 必须写 {@code lb:ws://}（本项目现有 5 条路由全是 {@code lb://}）、
 * Upgrade 头透传、多实例 sticky session、CORS 过滤器在升级阶段抛
 * {@code UnsupportedOperationException}。其中最危险的是<b>失败是静默的</b>：
 * 路由写错时 SockJS 会降级成 XHR 轮询，「看起来能用但极慢、日志空白」。
 * 这个拦截器无论走不走网关都要写，所以选它只付「鉴权有第二套实现」的代价。
 *
 * <h3>握手期做什么</h3>
 * 三件事，缺一不可：
 * <ol>
 *   <li><b>验签</b> —— token 有效则把 userId 写进 attributes</li>
 *   <li><b>降级标记</b> —— 无 token / token 过期 / 伪造：<b>放行但标匿名</b>。
 *       因为看弹幕是公开行为（契约 3.8 明写匿名可订阅），拒绝握手等于让人连
 *       历史弹幕都拉不到。</li>
 *   <li><b>登记标记</b> —— 给发送侧与关闭回调用</li>
 * </ol>
 *
 * <h3>为什么必须用 attributes 而不是 ThreadLocal</h3>
 * {@code UserContextHolder} 是 ThreadLocal，由 Servlet 拦截器在 HTTP 线程上 set。
 * STOMP 消息走 {@code clientInboundChannel} 的线程池，<b>不继承</b>。
 * 换过去的后果是「不抛任何异常、REST 通道正常、只有 WS 发不出去」——
 * 最像前端 bug 的后端 bug。attributes 是 STOMP 世界里唯一官方通道。
 */
public class DanmakuHandshakeInterceptor implements HandshakeInterceptor {

    /** 握手成功后 attributes 里的 userId（已登录时才有） */
    public static final String ATTR_USER_ID = "danmaku.userId";
    /** 握手成功后 attributes 里的匿名标记（Boolean.TRUE） */
    public static final String ATTR_ANONYMOUS = "danmaku.anonymous";
    /** 连接是否已登记进映射表 —— 关闭回调据此反查并清理 */
    public static final String ATTR_SESSION_TRACKED = "danmaku.tracked";
    /** SockJS 降级传输时 token 所在的 query 参数名 */
    private static final String QUERY_TOKEN = "token";

    private static final Logger log = LoggerFactory.getLogger(DanmakuHandshakeInterceptor.class);

    private final JwtUtils jwtUtils;

    public DanmakuHandshakeInterceptor(JwtUtils jwtUtils) {
        this.jwtUtils = jwtUtils;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request,
                                   ServerHttpResponse response,
                                   WebSocketHandler wsHandler,
                                   Map<String, Object> attributes) {
        Long userId = resolveUserId(request);
        attributes.put(ATTR_USER_ID, userId);
        attributes.put(ATTR_ANONYMOUS, userId == null);
        attributes.put(ATTR_SESSION_TRACKED, Boolean.TRUE);
        if (userId == null) {
            log.debug("弹幕 WS 匿名连接放行（只能订阅，不能发送）");
        }
        // 永远返回 true：鉴权失败降级为匿名，而不是拒绝握手。
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request,
                               ServerHttpResponse response,
                               WebSocketHandler wsHandler,
                               Exception exception) {
        // 无需处理：连接登记放在 afterSessionEstablished（那里才有 sessionId）。
    }

    /**
     * 两个来源都要读：header 与 query。
     *
     * <p>原因是 SockJS 的降级传输（xhr-streaming / xhr-polling）<b>不能带自定义 header</b>，
     * 而前端启用 SockJS 后会按可用性自动降级。少读一个来源的表现是：
     * 直连原生 WS 正常，一旦降级就全变成匿名 —— 且完全静默。</p>
     *
     * <p>注意这里从 {@code getURI()} 自己解析 query，而不是调 {@code getQueryParams()}：
     * 后者只在 <b>reactive</b>（WebFlux）的 ServerHttpRequest 上有，
     * 而 STOMP 的 {@code HandshakeInterceptor} 拿到的是 servlet 版接口，没有那个方法。</p>
     */
    private Long resolveUserId(ServerHttpRequest request) {
        String headerToken = stripBearer(
                request.getHeaders().getFirst(AuthHeaders.AUTHORIZATION));
        String queryToken = queryToken(request);
        return parseUserId(headerToken != null ? headerToken : queryToken);
    }

    private String stripBearer(String headerValue) {
        if (headerValue == null || !headerValue.startsWith(AuthHeaders.BEARER_PREFIX)) {
            // 不是 Bearer 开头就不当凭证：宽松接受会让任何其它认证方式变成绕过口
            return null;
        }
        return headerValue.substring(AuthHeaders.BEARER_PREFIX.length()).trim();
    }

    private String queryToken(ServerHttpRequest request) {
        URI uri = request.getURI();
        if (uri == null || uri.getQuery() == null) {
            return null;
        }
        for (String pair : uri.getQuery().split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && QUERY_TOKEN.equals(pair.substring(0, eq))) {
                try {
                    // URLDecoder：token 本身是 base64url，含 - 和 _，但 query 里可能被编码过
                    return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException malformed) {
                    return null;
                }
            }
        }
        return null;
    }

    /**
     * 验签并取 userId，任何异常都当作「没登录」。
     *
     * <p>不抛异常是刻意的：过期 token 是「这个人没登录成功」而非「服务故障」，
     * 抛出去会让整个握手失败，用户连公开弹幕都看不到。</p>
     */
    private Long parseUserId(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            return jwtUtils.getUserIdFromToken(token);
        } catch (RuntimeException invalidOrExpired) {
            log.debug("弹幕 WS token 校验失败，降级为匿名连接");
            return null;
        }
    }
}