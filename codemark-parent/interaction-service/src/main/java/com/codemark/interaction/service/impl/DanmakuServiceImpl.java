package com.codemark.interaction.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.interaction.entity.Danmaku;
import com.codemark.interaction.mapper.DanmakuMapper;
import com.codemark.interaction.service.DanmakuService;
import com.codemark.interaction.dto.DanmakuCreateDTO;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

/**
 * 弹幕实现（Day19）。
 *
 * <p>长度校验在 Service 里而不在只在 DTO 上做 {@code @Size}：
 * {@code @Size} 只在走 {@code @Valid} 的 HTTP 入口生效，
 * 而 Day32 改成 Kafka 异步落库后会有一条不经 Web 的路径 —— 那时校验就丢了。
 * 两处都留是刻意的：DTO 上那层给前端友好的报错，Service 这层是真正的守门。</p>
 */
@Service
public class DanmakuServiceImpl extends ServiceImpl<DanmakuMapper, Danmaku> implements DanmakuService {

    /** 契约 3.7：文本 1–64 字符，与 DTO 的 @Size(max=64) 同源 */
    private static final int MAX_TEXT_LENGTH = 64;
    private static final String DEFAULT_COLOR = "#FFFFFF";
    private static final byte DEFAULT_MODE = 1;
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    /** end 未传时的上界：视频总时长服务端不知道，用一个足够大的值代替「不限」 */
    private static final BigDecimal MAX_TIME_POINT = new BigDecimal("999999.99");

    @Override
    public List<Danmaku> listByRange(Long contentId, BigDecimal start, BigDecimal end) {
        return baseMapper.selectByContentIdAndRange(contentId,
                start == null ? ZERO : start,
                end == null ? MAX_TIME_POINT : end);
    }

    @Override
    public Danmaku send(Long userId, DanmakuCreateDTO dto) {
        String text = normalizeText(dto.getText());
        validateMode(dto.getMode());
        validatePlayTime(dto.getPlayTime());

        Danmaku row = new Danmaku();
        row.setContentId(dto.getContentId());
        row.setUserId(userId);
        row.setText(text);
        row.setPlayTime(dto.getPlayTime());
        row.setColor(dto.getColor() == null || dto.getColor().isBlank() ? DEFAULT_COLOR : dto.getColor());
        row.setMode(dto.getMode() == null ? DEFAULT_MODE : dto.getMode());
        baseMapper.insert(row);
        return row;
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

    /**
     * mode 只认 1/2/3。<b>非法值直接拒，不静默改成 1</b> ——
     * 静默兜底会让前端的 bug 永远发现不了（弹幕全在滚动，开发者以为顶部模式生效了）。
     */
    private void validateMode(Byte mode) {
        if (mode != null && mode != 1 && mode != 2 && mode != 3) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
    }

    /**
     * playTime 不能为负。与 {@code @DecimalMin} 重复是有意的 ——
     * 注解只在 HTTP 入口生效，Service 这层是给非 HTTP 路径（Day32 的 Kafka 消费者）兜底的。
     */
    private void validatePlayTime(BigDecimal playTime) {
        if (playTime == null || playTime.compareTo(ZERO) < 0) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
    }
}