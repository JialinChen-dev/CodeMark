package com.codemark.interaction.ws;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.interaction.dto.DanmakuCreateDTO;
import com.codemark.interaction.dto.DanmakuVO;
import com.codemark.interaction.service.DanmakuService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;

import java.util.Map;

/**
 * 弹幕实时推送的<b>发送侧</b>（契约 3.8 的 {@code /app/danmaku}），STOMP 消息处理器。
 * 名字刻意避开 Controller：与 HTTP 的
 * {@code com.codemark.interaction.controller.DanmakuController}
 * 同名类会让 Spring 报 {@code ConflictingBeanDefinitionException}（bean 名默认取类名首字母小写）。
 */
@Controller
public class DanmakuMessageHandler {

    private static final Logger log = LoggerFactory.getLogger(DanmakuMessageHandler.class);

    private final DanmakuService danmakuService;
    private final SimpMessagingTemplate messagingTemplate;

    public DanmakuMessageHandler(DanmakuService danmakuService, SimpMessagingTemplate messagingTemplate) {
        this.danmakuService = danmakuService;
        this.messagingTemplate = messagingTemplate;
    }

    /**
     * 客户端发到 {@code /app/danmaku}，服务端广播到 {@code /topic/danmaku/{contentId}}。
     *
     * <h3>第二道门：身份只认 sessionAttributes</h3>
     * 握手期那道门验的是「这条连接是谁」；这里验的是「这条消息归不归它」。
     * 攻击者用合法账号甚至匿名建立连接后，试图在payload 里伪造 userId —— 第一道门
     * 看不见这个字段，它只管连接。而 {@link DanmakuCreateDTO} 根本没有 userId 字段
     * （DTO 字段清单即白名单），冒名在类型层面就不可能。
     *
     * <p>
     * ⚠️ 但仍要显式校验匿名：匿名连接可以订阅（看弹幕是公开的），
     * 但契约 3.8 明写「匿名连接只允许订阅，不允许发送」。
     * </p>
     *
     * @param sessionAttributes 握手期绑定的会话属性。STOMP 消息对象自带，
     *                          这是 WS 世界里唯一能跨「握手→消息」传递身份的地方
     *                          —— {@code UserContextHolder} 是 ThreadLocal，
     *                          由 Servlet 拦截器在 HTTP 线程 set，而消息走
     *                          {@code clientInboundChannel} 线程池，<b>不继承</b>
     * @param dto弹幕内容，字段白名单见    {@link DanmakuCreateDTO}
     */
    @MessageMapping("/danmaku")
    public void send(@org.springframework.lang.Nullable Map<String, Object> sessionAttributes,
            @Payload DanmakuCreateDTO dto) {
        Long userId = requireUserId(sessionAttributes);
        DanmakuVO saved = danmakuService.send(userId, dto);
        messagingTemplate.convertAndSend("/topic/danmaku/" + saved.getContentId(), saved);
        // 日志里记userId 而不是返回体：VO 刻意不带 userId（观众不该知道是谁发的），
        // 但排查「谁刷屏」时又需要它
        log.debug("弹幕已广播：contentId={}, userId={}", saved.getContentId(), userId);
    }

    /**
     * 从会话属性取已登录身份，取不到就是匿名 → 401。
     *
     * <p>
     * 用卫语句而不是「取到 null 就当匿名」：契约要求匿名不能发送，
     * 而匿名不能发与「未登录」在 HTTP 状态上是同一个语义（401）。
     * </p>
     *
     * <p>
     * ⚠️ 只接受 {@code Long}，不做 {@code toString()} 转换：
     * 握手期放进去的必须是 Long，若哪天改成 String，静默转换会拿到错误 id 并冒名成功。
     * </p>
     */
    private Long requireUserId(Map<String, Object> sessionAttributes) {
        if (sessionAttributes == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        Object raw = sessionAttributes.get(DanmakuHandshakeInterceptor.ATTR_USER_ID);
        if (!(raw instanceof Long userId)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return userId;
    }
}