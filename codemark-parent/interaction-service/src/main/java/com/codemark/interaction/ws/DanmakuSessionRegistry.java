package com.codemark.interaction.ws;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 连接登记表 + 消息入站拦截器（Day19）。
 *
 * <h3>为什么需要这张表</h3>
 * {@code WebSocketSession} → userId 的映射只在握手时用过一次就丢了。
 * 而{@code afterSessionClosed} 回调只给sessionId，<b>不告诉你是谁断的</b>。
 * 不登记的话，关闭时无法反查，于是：连接表只增不减（内存泄漏）、
 * 僵尸连接还在往 topic 推消息（没人收但服务端在广播）。
 *
 * <h3>为什么不能靠 UserContextHolder</h3>
 * 它是 ThreadLocal，由 Servlet 拦截器在 HTTP 线程上 set。
 * STOMP 消息走 {@code clientInboundChannel} 的线程池，<b>不继承</b>。
 * 换过去的后果是「不抛任何异常、REST 通道正常、只有 WS 发不出去」——
 * 最像前端 bug 的后端 bug。所以身份必须跟着 session 走，也就是这张表。
 *
 * <p>⚠️ 发送侧二次校验也靠它：握手期判过「是不是本人」，发送时还要判「当前这条消息
 * 是不是本人发的」。两道门不能互替—— 握手判的是连接身份，发送判的是消息归属。</p>
 */
@Component
public class DanmakuSessionRegistry implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(DanmakuSessionRegistry.class);

    /** sessionId → userId（匿名连接不在表里：它没有可清理的身份，也没有可校验的身份） */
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
            // 匿名连接不登记：它没有可清理的身份，也没有可校验的身份
            return;
        }
        userIdBySession.put(sessionId, (Long) userId);
    }

    /**
     * 连接关闭时清理。必须做，且必须在关闭时做。
     *
     * <p>用 public 而不是放在 ChannelInterceptor 里是因为触发时机不同：
     * ChannelInterceptor 只在消息流上被调用，<b>纯静默断开不经过它</b>
     * （对端直接关 TCP、或心跳超时由容器清理）。只有 WebSocketHandler 的
     * afterConnectionClosed 才是可靠的关闭信号。</p>
     */
    public void unregister(WebSocketSession session) {
        Long removed = userIdBySession.remove(session.getId());
        if (removed != null) {
            log.debug("清理弹幕 WS 连接映射：userId={}", removed);
        }
    }

    /** 某用户当前有几个弹幕连接。测试与将来限流用。 */
    public int connectionCountOf(Long userId) {
        return (int) userIdBySession.values().stream().filter(userId::equals).count();
    }

    /** 当前登记的连接总数。测试断言「关闭后表不涨」用。 */
    public int trackedCount() {
        return userIdBySession.size();
    }

    Set<String> trackedSessionIds() {
        return Set.copyOf(userIdBySession.keySet());
    }
}