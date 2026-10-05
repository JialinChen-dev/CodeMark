package com.codemark.interaction.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.result.Result;
import com.codemark.common.exception.ErrorCode;
import com.codemark.interaction.entity.Danmaku;
import com.codemark.interaction.mapper.DanmakuMapper;
import com.codemark.interaction.service.DanmakuService;
import com.codemark.interaction.dto.DanmakuCreateDTO;
import com.codemark.interaction.dto.DanmakuMode;
import com.codemark.interaction.dto.DanmakuVO;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

/**
 * 弹幕实现（Day19）。
 *
 * <p>长度校验在 Service 里而不在只靠 DTO 的 {@code @Size}：
 * {@code @Size} 只在走 {@code @Valid} 的 HTTP 入口生效，
 * 而 Day32 改成 Kafka 异步落库后会有一条不经 Web 的路径 —— 那时校验就丢了。
 * 两处都留是刻意的：DTO 上那层给前端友好的报错，Service 这层是真正的守门。</p>
 */
@Service
public class DanmakuServiceImpl extends ServiceImpl<DanmakuMapper, Danmaku> implements DanmakuService {

    private final DanmakuRateLimiter rateLimiter;
    private final ContentFeignClient contentFeignClient;

    public DanmakuServiceImpl(DanmakuRateLimiter rateLimiter,
                              ContentFeignClient contentFeignClient) {
        this.rateLimiter = rateLimiter;
        this.contentFeignClient = contentFeignClient;
    }

    /** 契约 3.7：文本 1–64 字符，与 DTO 的 @Size(max=64) 同源 */
    private static final int MAX_TEXT_LENGTH = 64;
    /** 契约 3.7：颜色缺省值 */
    private static final String DEFAULT_COLOR = "#FFFFFF";
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    /** end 未传时的上界：视频总时长服务端不知道，用一个足够大的值代替「不限」 */
    private static final BigDecimal MAX_TIME_POINT = new BigDecimal("999999.99");

    @Override
    public List<DanmakuVO> listByRange(Long contentId, BigDecimal start, BigDecimal end) {
        requireContentExists(contentId);
        List<Danmaku> rows = baseMapper.selectByContentIdAndRange(contentId,
                start == null ? ZERO : start,
                end == null ? MAX_TIME_POINT : end);
        return rows.stream().map(this::toVO).toList();
    }

    @Override
    public DanmakuVO send(Long userId, DanmakuCreateDTO dto) {
        requireContentExists(dto.getContentId());
        // 频控在存在性校验之后、参数校验之前：先确认视频是真的，
        // 再挡刷屏，最后才校验内容。反过来的话，一次连击会把
        // 长度与颜色校验都跑 N遍，白烧 CPU。
        rateLimiter.checkAndConsume(userId);
        Danmaku row = new Danmaku();
        row.setContentId(dto.getContentId());
        row.setUserId(userId);
        row.setText(normalizeText(dto.getText()));
        row.setPlayTime(requireNonNegativePlayTime(dto.getPlayTime()));
        row.setColor(resolveColor(dto.getColor()));
        row.setMode(resolveMode(dto.getMode()));
        baseMapper.insert(row);
        return toVO(row);
    }

    /**
     * Entity → 对外 VO。剥掉 userId 与 updatedAt：契约 3.6 的字段表里没有这两项，
     * 而弹幕的观众不该知道是谁发的。
     */
    private DanmakuVO toVO(Danmaku row) {
        DanmakuVO vo = new DanmakuVO();
        vo.setId(row.getId());
        vo.setContentId(row.getContentId());
        vo.setText(row.getText());
        vo.setPlayTime(row.getPlayTime());
        vo.setColor(row.getColor());
        vo.setMode(row.getMode());
        vo.setCreatedAt(row.getCreatedAt());
        return vo;
    }

    /**
     * 契约 3.6 / 3.7：内容不存在一律 2001。
     *
     * <p>为什么互动服务要问 content-service：弹幕挂在视频上，
     * 视频没了弹幕就是孤儿数据。而「跨库直查等于把服务边界拆掉」
     * （理由见 {@code InternalContentController} 的类注释）。</p>
     *
     * <p>⚠️ 先频控还是先校验存在性：先校验存在性。多一次 Feign 调用只发生在
     * 「视频真不存在」时，那本来也不是高频路径；反过来会让恶意刷屏把
     * content-service 也打穿。</p>
     */
    private void requireContentExists(Long contentId) {
        Result<Boolean> result = contentFeignClient.contentExists(contentId);
        if (!result.isSuccess() || !Boolean.TRUE.equals(result.getData())) {
            throw new BusinessException(ErrorCode.CONTENT_NOT_FOUND);
        }
    }

    /**
     * 去掉首尾空白后再判长度。
     *
     * <p>为什么不先判再 trim：{@code "  "} 长度是 2，按长度检查会放行，
     * 存进去就是一条看不见的空白弹幕。</p>
     */
    private String normalizeText(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty() || text.length() > MAX_TEXT_LENGTH) {
            throw new BusinessException(ErrorCode.DANMAKU_TOO_LONG);
        }
        return text;
    }

    private String resolveColor(String color) {
        return color == null || color.isBlank() ? DEFAULT_COLOR : color;
    }

    private Byte resolveMode(Byte mode) {
        if (!DanmakuMode.isValid(mode)) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        return mode == null ? DanmakuMode.defaultMode().getCode() : mode;
    }

    /**
     * playTime 不能为负。与 {@code @DecimalMin} 重复是有意的 ——
     * 注解只在 HTTP 入口生效，Service 这层是给非 HTTP 路径（Day32 的 Kafka 消费者）兜底的。
     */
    private BigDecimal requireNonNegativePlayTime(BigDecimal playTime) {
        if (playTime == null || playTime.compareTo(ZERO) < 0) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        return playTime;
    }
}