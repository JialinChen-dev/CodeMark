package com.codemark.interaction.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.codemark.interaction.dto.DanmakuCreateDTO;
import com.codemark.interaction.entity.Danmaku;
import com.codemark.interaction.dto.DanmakuVO;

import java.math.BigDecimal;
import java.util.List;

/**
 * 弹幕服务（契约 3.6 / 3.7，Day19）。
 *
 * <p>协议分工（ADR-018 决策 C）：<b>历史走 HTTP、实时走 WebSocket</b>。
 * 两类需求的时间方向不同 —— 历史是「一次性、有明确边界的查询」，
 * 实时是「没有结束时刻的推送」；用同一个协议服务两者，等于把两种生命周期混在一起。</p>
 */
public interface DanmakuService extends IService<Danmaku> {

    /**
     * 按时间区间取历史弹幕（契约 3.6）。
     *
     * <p>闭区间 {@code [start, end]}。服务端<b>不认识「段」</b>：
     * 60 秒分段是前端的调用策略（契约 3.6.1），这里永远只做一次区间查询。</p>
     *
     * @param contentId 视频内容 ID
     * @param start起始秒，默认 0
     * @param end      结束秒，null 表示不限
     */
    List<DanmakuVO> listByRange(Long contentId, BigDecimal start, BigDecimal end);

    /**
     * 发送弹幕（契约 3.7，同步落库版；Day32 会改成异步管道）。
     *
     * @param userId 发送者，取自会话上下文，<b>不接受</b>请求体传入
     */
    DanmakuVO send(Long userId, DanmakuCreateDTO dto);
}