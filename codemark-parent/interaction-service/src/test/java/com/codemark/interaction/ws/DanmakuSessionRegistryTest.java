package com.codemark.interaction.ws;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Day19 L1 第 3 条：<b>连接关闭时清理映射</b>。
 *
 * <p>Seam：{@link DanmakuSessionRegistry} 的登记 / 清理 + 装饰器的关闭回调。</p>
 *
 * <h3>为什么这个用例必须有</h3>
 * 清理逻辑写对了但<b>没接线</b>，症状是「功能全对、测试全绿、跑几天后内存一路涨」——
 * 因为半开连接与僵尸连接都不会报任何错。唯一能抓住它的办法是
 * <b>真的调一次 {@code afterConnectionClosed}</b>，然后断言映射表变空。
 */
class DanmakuSessionRegistryTest {

    private static final String SESSION_ID = "sess-1";
    private static final long USER_ID = 7L;

    private DanmakuSessionRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new DanmakuSessionRegistry();
    }

    @Test
    @DisplayName("CONNECT 帧登记映射；匿名连接不登记")
    void tracksLoggedInOnly() {
        registry.preSend(connectFrame(SESSION_ID, USER_ID), null);
        registry.preSend(connectFrame("sess-anon", null), null);

        // 匿名连接不登记：它没有可清理的身份，也没有可校验的身份
        assertThat(registry.connectionCountOf(USER_ID)).isEqualTo(1);
        assertThat(registry.connectionCountOf(999L)).isZero();
    }

    @Test
    @DisplayName("非 CONNECT 帧不登记（SUBSCRIBE / MESSAGE / 心跳都不该建映射）")
    void ignoresNonConnectFrames() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setSessionId(SESSION_ID);
        Map<String, Object> sessionAttributes = new HashMap<>();
        sessionAttributes.put(DanmakuHandshakeInterceptor.ATTR_USER_ID, USER_ID);
        accessor.setSessionAttributes(sessionAttributes);
        accessor.setLeaveMutable(true);

        registry.preSend(MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders()), null);

        assertThat(registry.connectionCountOf(USER_ID)).isZero();
    }

    @Test
    @DisplayName("关闭连接后映射被清掉 —— 这条就是「别让连接表只增不减」的防线")
    void unregisterOnClose() throws Exception {
        registry.preSend(connectFrame(SESSION_ID, USER_ID), null);
        assertThat(registry.connectionCountOf(USER_ID)).isEqualTo(1);

        invokeCloseCallback(SESSION_ID);

        assertThat(registry.connectionCountOf(USER_ID)).isZero();
    }

    @Test
    @DisplayName("关闭时会委派给真正的 handler（装饰器的意义就在于不吞掉原有行为）")
    void delegatesToOriginalHandlerOnClose() throws Exception {
        WebSocketHandler target = mock(WebSocketHandler.class);
        WebSocketSession session = mock(WebSocketSession.class);
        org.mockito.Mockito.when(session.getId()).thenReturn(SESSION_ID);

        decorate(target).afterConnectionClosed(session, CloseStatus.NORMAL);

        verify(target).afterConnectionClosed(session, CloseStatus.NORMAL);
    }

    @Test
    @DisplayName("关闭一个从未登记的连接不会抛异常（重复关闭、心跳超时都可能触发）")
    void closingUnknownSessionIsSafe() throws Exception {
        decorate(mock(WebSocketHandler.class))
                .afterConnectionClosed(mock(WebSocketSession.class), CloseStatus.SERVER_ERROR);
    }

    private WebSocketHandler decorate(WebSocketHandler target) {
        WebSocketHandlerDecoratorFactory factory = DanmakuSessionRegistry.cleanupOnClose(registry);
        return factory.decorate(target);
    }

    private void invokeCloseCallback(String sessionId) throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        org.mockito.Mockito.when(session.getId()).thenReturn(sessionId);
        decorate(mock(WebSocketHandler.class)).afterConnectionClosed(session, CloseStatus.NORMAL);
    }

    private org.springframework.messaging.Message<byte[]> connectFrame(String sessionId, Long userId) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setSessionId(sessionId);
        Map<String, Object> sessionAttributes = new HashMap<>();
        if (userId != null) {
            sessionAttributes.put(DanmakuHandshakeInterceptor.ATTR_USER_ID, userId);
            sessionAttributes.put(DanmakuHandshakeInterceptor.ATTR_ANONYMOUS, Boolean.FALSE);
        } else {
            sessionAttributes.put(DanmakuHandshakeInterceptor.ATTR_ANONYMOUS, Boolean.TRUE);
        }
        accessor.setSessionAttributes(sessionAttributes);
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}