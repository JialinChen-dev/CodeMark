package com.codemark.interaction.ws;

import com.codemark.interaction.dto.DanmakuVO;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

/**
 * 弹幕广播（契约 3.8 的 {@code /topic/danmaku/{contentId}}）。
 * HTTP 发送与 STOMP 发送两条入口共用，避免两处各拼一次目的地。
 */
@Component
public class DanmakuBroadcaster {

    private final SimpMessagingTemplate messagingTemplate;

    public DanmakuBroadcaster(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    public void broadcast(DanmakuVO danmaku) {
        // contentId 必须在目的地里：否则所有视频的弹幕会混进同一个 topic
        messagingTemplate.convertAndSend("/topic/danmaku/" + danmaku.getContentId(), danmaku);
    }
}
