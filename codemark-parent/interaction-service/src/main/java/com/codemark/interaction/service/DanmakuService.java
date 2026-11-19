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
     * 按时间区间取历史弹幕
     *
     * <p>闭区间 {@code [start, end]}。服务端<b>不认识「段」</b>：
     * 60 秒分段是前端的调用策略（契约 3.6.1），这里永远只做一次区间查询。</p>
     *
     * @param contentId 视频内容 ID
     * @param start 起始秒，默认 0
     * @param end      结束秒，null 表示不限
     */
    List<DanmakuVO> listByRange(Long contentId, BigDecimal start, BigDecimal end);

    /**
     * Day35-D 增量拉取：取游标 {@code (since, sinceId)} 之后的新弹幕，最多 {@code limit} 条。
     *
     * <p>给「已连上播放页、只想补新出现的弹幕」的客户端用（断线重连补洞、
     * 不支持 WebSocket 的端）。返回条数等于 {@code limit} 表示可能还有剩余，
     * 客户端用最后一行的 {@code playTime}/{@code id} 继续拉。</p>
     *
     * @param since   游标时间点（秒），null 视为 0
     * @param sinceId 同一 time_point 内的游标 id，用于打破平局，null 视为 0
     * @param limit   本批上限，null 取默认值，超出范围会被夹到区间内
     */
    List<DanmakuVO> listSince(Long contentId, BigDecimal since, Long sinceId, Integer limit);

    /**
     * 发送弹幕（契约 3.7，同步落库版；Day32 会改成异步管道）。
     *
     * @param userId 发送者，取自会话上下文，<b>不接受</b>请求体传入
     */
    DanmakuVO send(Long userId, DanmakuCreateDTO dto);
}