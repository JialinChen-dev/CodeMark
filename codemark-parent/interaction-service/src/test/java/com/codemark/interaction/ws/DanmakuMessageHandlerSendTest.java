package com.codemark.interaction.ws;

import com.codemark.common.exception.BusinessException;
import com.codemark.interaction.dto.DanmakuCreateDTO;
import com.codemark.interaction.dto.DanmakuVO;
import com.codemark.interaction.service.DanmakuService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day19 L1 第二道门：发送侧的<b>身份二次校验</b>。
 *
 * <p>Seam：{@link DanmakuMessageHandler#send}（WS 消息处理器）。
 * 观察的是「带身份的连接发消息 → 落库用会话里的 userId」、
 * 「匿名连接发消息 → 抛 401」。</p>
 *
 * <h3>为什么握手那道门不够、还要第二道</h3>
 * 握手期验的是「<b>这条连接</b>是谁」。发送期验的是「<b>这条消息</b>归不归它」。
 * 攻击者在握手时用一个合法账号（甚至匿名）建立连接，
 * 然后尝试用伪造的 {@code userId} 字段往消息体里塞别人的 id —— 第一道门看不见这个字段，
 * 它只管连接。所以 payload 里的身份一律不认，<b>只认 sessionAttributes 里绑定的那个</b>。
 *
 * <p>两道门不重复也不能互替：少第一道，匿名连接能占资源；
 * 少第二道，伪造 userId 能冒名发弹幕。</p>
 */
@ExtendWith(MockitoExtension.class)
class DanmakuMessageHandlerSendTest {

    @Mock
    private DanmakuService danmakuService;

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    private DanmakuMessageHandler controller;

    /** 已落库的弹幕：处理器要拿它的 contentId 去拼广播目的地 */
    private DanmakuVO savedDanmaku() {
        DanmakuVO saved = new DanmakuVO();
        saved.setId(1001L);
        saved.setContentId(700L);
        saved.setText("前方高能");
        saved.setPlayTime(new BigDecimal("12.35"));
        return saved;
    }

    @BeforeEach
    void createHandler() {
        controller = new DanmakuMessageHandler(danmakuService, messagingTemplate);
    }

    @Test
    @DisplayName("已登录连接发送 → 落库用会话绑定的 userId，不信payload 里的")
    void usesSessionIdentityNotPayload() {
        Map<String, Object> sessionAttributes = new HashMap<>();
        sessionAttributes.put(DanmakuHandshakeInterceptor.ATTR_USER_ID, 7L);

        DanmakuCreateDTO dto = new DanmakuCreateDTO();
        dto.setContentId(700L);
        dto.setText("前方高能");
        dto.setPlayTime(new BigDecimal("12.35"));
        // 注意：DanmakuCreateDTO 里根本没有 userId 字段。
        // 契约 3.7 的请求体只有 contentId/text/playTime/color/mode ——
        // 「DTO 字段清单就是白名单」这条红线让冒名在类型层面就不可能发生。
        when(danmakuService.send(anyLong(), any(DanmakuCreateDTO.class))).thenReturn(savedDanmaku());

        controller.send(sessionAttributes, dto);

        verify(danmakuService).send(org.mockito.ArgumentMatchers.eq(7L), any(DanmakuCreateDTO.class));
        // 广播目的地必须带上 contentId，否则所有视频的弹幕会混在一个 topic 里
        verify(messagingTemplate).convertAndSend(eq("/topic/danmaku/700"), any(DanmakuVO.class));
    }

    @Test
    @DisplayName("匿名连接发送 → 401，一条都不落库")
    void anonymousCannotSend() {
        Map<String, Object> sessionAttributes = new HashMap<>();
        sessionAttributes.put(DanmakuHandshakeInterceptor.ATTR_ANONYMOUS, Boolean.TRUE);

        DanmakuCreateDTO dto = new DanmakuCreateDTO();
        dto.setContentId(700L);
        dto.setText("匿名弹幕");
        dto.setPlayTime(new BigDecimal("1.00"));

        assertThatThrownBy(() -> controller.send(sessionAttributes, dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(401);

        verify(danmakuService, never()).send(anyLong(), any());
    }

    @Test
    @DisplayName("sessionAttributes 为空（不该发生，但要兜住）→ 当匿名处理，不 NPE")
    void nullSessionAttributesTreatedAsAnonymous() {
        DanmakuCreateDTO dto = new DanmakuCreateDTO();
        dto.setContentId(700L);
        dto.setText("文本");
        dto.setPlayTime(new BigDecimal("1.00"));

        // 断言「抛业务异常」而不是「抛 NPE」：
        // NPE 会变成 500，前端分不清是服务挂了还是自己没登录。
        assertThatThrownBy(() -> controller.send(null, dto))
                .isInstanceOf(BusinessException.class);
        verify(danmakuService, never()).send(anyLong(), any());
    }

    @Test
    @DisplayName("sessionAttributes 里userId 类型不对 → 401，不做强制转换")
    void wrongTypeUserIdRejected() {
        // 握手期放进去的必须是 Long。若哪天改成放 String，
        // 这里静默 toString 转出来会得到错误 id 并冒名成功。
        Map<String, Object> sessionAttributes = new HashMap<>();
        sessionAttributes.put(DanmakuHandshakeInterceptor.ATTR_USER_ID, "7");

        DanmakuCreateDTO dto = new DanmakuCreateDTO();
        dto.setContentId(700L);
        dto.setText("文本");
        dto.setPlayTime(new BigDecimal("1.00"));

        assertThatThrownBy(() -> controller.send(sessionAttributes, dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(401);
    }

}
