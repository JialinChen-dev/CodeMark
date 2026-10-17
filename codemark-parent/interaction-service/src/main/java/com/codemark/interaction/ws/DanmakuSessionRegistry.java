package com.codemark.interaction.ws;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;
import org.springframework.web.socket.WebSocketSession;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 连接登记表 + 消息入站拦截器（Day19）。
 *
 * <h3>为什么需要这张表</h3>
 * {@code WebSocketSession} → userId 的映射只在握手时用过一次就丢了。
 * 而关闭回调只给 {@code sessionId}，<b>不告诉你是谁断的</b>。
 * 不登记也不清理的话：连接表只增不减（内存泄漏），
 * 而且僵尸连接还在往 topic 广播（没人收但服务端在发）。
 *
 * <h3>为什么不能靠 UserContextHolder</h3>
 * 它是 ThreadLocal，由 Servlet 拦截器在 HTTP 线程上 set。
 * STOMP 消息走 {@code clientInboundChannel} 的线程池，<b>不继承</b>。
 * 换过去的后果是「不抛任何异常、REST 通道正常、只有 WS 发不出去」——
 * 最像前端 bug 的后端 bug。所以身份必须跟着 session 走，也就是这张表。
 *
 * <p>⚠️ 发送侧二次校验也靠它：握手期判过「连接是不是本人」，
 * 发送时还要判「这条消息是不是本人发的」。两道门不能互替 ——
 * 握手判的是连接身份，发送判的是消息归属。</p>
 */
@Component
public class DanmakuSessionRegistry implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(DanmakuSessionRegistry.class);

    /** sessionId → userId（匿名连接不登记：它没有可清理的身份） */
    private final Map<String, Long> userIdBySession = new ConcurrentHashMap<>();

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        // 用 StompHeaderAccessor.wrap(Message) 的单参数重载。
        // 两参数版（继承来的 wrap(MessageHeaders, Class)）在本工程 classpath 下会让编译器
        // 去解析 javax.annotation.meta.When（Mockito 的注解处理器带来的），报「找不到符号 When.MAYBE」
        // —— 一个与业务代码毫无关系的错误。单参数版无泛型歧义。
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(message);
        if (accessor == null) {
            return message;
        }
        // CONNECT 帧到达时 session 已建立，但业务订阅（SUBSCRIBE）还没发生
        if (StompCommand.CONNECT.equals(accessor.getCommand())) {
            track(accessor.getSessionId(), accessor.getSessionAttributes());
        }
        return message;
    }

    private void track(String sessionId, Map<String, Object> sessionAttributes) {
        if (sessionId == null || sessionAttributes == null) {
            return;
        }
        Object userId = sessionAttributes.get(DanmakuHandshakeInterceptor.ATTR_USER_ID);
        if (userId == null) {
            // 匿名连接不登记：没有可清理的身份，也没有可校验的身份
            return;
        }
        userIdBySession.put(sessionId, (Long) userId);
    }

    /**
     * 连接关闭时清理。必须做，且必须在关闭时做。
     *
     * <p>
     * 触发时机只有这里可靠：{@code ChannelInterceptor} 只在消息流上被调用，
     * <b>纯静默断开不经过它</b>（对端直接关 TCP、或心跳超时由容器清理）。
     * 所以配一个 {@link WebSocketHandlerDecoratorFactory} 从
     * {@code afterConnectionClosed} 反查并清理。
     * </p>
     */
    public void unregister(WebSocketSession session) {
        // session.getId() 理论上不会是 null（容器保证），
        // 但 map.remove(null) 会 NPE，而这里的 NPE 会打断 afterConnectionClosed
        // —— 症状是「连接没关掉」，比泄漏更难查。所以先挡一道。
        if (session == null || session.getId() == null) {
            return;
        }
        Long removed = userIdBySession.remove(session.getId());
        if (removed != null) {
            log.debug("清理弹幕 WS 连接映射：userId={}", removed);
        }
    }

    /**
     * 某用户当前有几个弹幕连接。
     *
     * <p>
     * 比较方向是 {@code value.equals(userId)} 而不是 {@code userId.equals(value)}：
     * 后者在 map 里存了 null 元素时会 NPE，而 userId 来自会话、理论上也可能为 null。
     * </p>
     */
    public int connectionCountOf(Long userId) {
        if (userId == null) {
            return 0;
        }
        return (int) userIdBySession.values().stream().filter(userId::equals).count();
    }

    /**
     * 把 {@link #unregister} 接到真实的关闭回调上。
     *
     * <p>
     * 为什么必须显式接线：{@code unregister} 本身不会被 Spring 调用 ——
     * 它是本类的一个方法，不是生命周期回调。少这一步的表现是
     * 「功能全对、测试全绿、跑几天后内存一路涨」，因为没有任何东西会报它。
     * </p>
     */
    public static WebSocketHandlerDecoratorFactory cleanupOnClose(DanmakuSessionRegistry registry) {
        return handler -> new CleanupDecorator(handler, registry);
    }

    /**
     * 关闭时清映射的装饰器。
     *
     * <p>
     * 抽成具名类而不是匿名类：匿名类里用不了 lambda 参数 {@code handler}
     * 构造父类（它不在匿名类的词法作用域里），必须先把引用存成字段 ——
     * 具名类让这件事自然，不用再绕。
     * </p>
     */
    private static final class CleanupDecorator extends WebSocketHandlerDecorator {

        private final DanmakuSessionRegistry registry;

        private CleanupDecorator(WebSocketHandler delegate, DanmakuSessionRegistry registry) {
            super(delegate);
            this.registry = registry;
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus closeStatus)
                throws Exception {
            // 先清映射再交给父类：反过来的话，父类可能在清理前就把连接释放了，
            // 而我们需要的 sessionId 拿不到
            registry.unregister(session);
            // 委派给真正的 handler（它可能还有自己的清理要做）。
            // 用 getDelegate() 而不是 super —— WebSocketHandlerDecorator 继承的是
            // WebSocketHandler 接口的默认方法，直接 super. 调用会命中接口签名
            // （声明了 Exception），编译期就得处理一个这里不存在的 checked 异常。
            getDelegate().afterConnectionClosed(session, closeStatus);
        }
    }
}