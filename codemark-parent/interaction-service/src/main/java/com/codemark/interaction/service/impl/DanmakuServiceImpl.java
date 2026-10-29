package com.codemark.interaction.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.result.Result;
import com.codemark.interaction.config.KafkaPublishProperties;
import com.codemark.interaction.config.KafkaTopicConfig;
import com.codemark.interaction.dto.DanmakuContract;
import com.codemark.interaction.dto.DanmakuCreateDTO;
import com.codemark.interaction.dto.DanmakuMode;
import com.codemark.interaction.dto.DanmakuVO;
import com.codemark.interaction.entity.Danmaku;
import com.codemark.interaction.mapper.DanmakuMapper;
import com.codemark.interaction.messaging.DanmakuEvent;
import com.codemark.interaction.messaging.KafkaEventPublisher;
import com.codemark.interaction.service.DanmakuService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 弹幕实现（Day19）。
 *
 * <p>
 * 长度校验在 Service 里而不在只靠 DTO 的 {@code @Size}：
 * {@code @Size} 只在走 {@code @Valid} 的 HTTP 入口生效，
 * 而 Day32 改成 Kafka 异步落库后会有一条不经 Web 的路径 —— 那时校验就丢了。
 * 两处都留是刻意的：DTO 上那层给前端友好的报错，Service 这层是真正的守门。
 * </p>
 */
@Service
public class DanmakuServiceImpl extends ServiceImpl<DanmakuMapper, Danmaku> implements DanmakuService {

    private static final Logger log = LoggerFactory.getLogger(DanmakuServiceImpl.class);

    private final DanmakuRateLimiter rateLimiter;
    private final ContentFeignClient contentFeignClient;
    private final KafkaEventPublisher eventPublisher;
    private final KafkaPublishProperties kafkaProperties;

    public DanmakuServiceImpl(DanmakuRateLimiter rateLimiter,
            ContentFeignClient contentFeignClient,
            KafkaEventPublisher eventPublisher,
            KafkaPublishProperties kafkaProperties) {
        this.rateLimiter = rateLimiter;
        this.contentFeignClient = contentFeignClient;
        this.eventPublisher = eventPublisher;
        this.kafkaProperties = kafkaProperties;
    }

    /** 契约 3.7 的文本长度与默认颜色已收敛到 {@link DanmakuContract}（漂移点 P11） */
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
        //确认内容存在
        requireContentExists(dto.getContentId());
        // 频控在存在性校验之后、参数校验之前
        // 再挡刷屏，最后才校验内容。反过来的话，一次连击会把
        // 长度与颜色校验都跑 N遍，白烧 CPU。
        rateLimiter.checkAndConsume(userId);
        // 开关只在这里判断一次；生产者内部不再判 enabled，避免「业务以为发了、生产者却 drop」
        return kafkaProperties.isEnabled() ? sendAsync(userId, dto) : sendSync(userId, dto);
    }

    /** 默认路径：与 Day19 完全一致 —— 落库后返回库里的雪花 id */
    private DanmakuVO sendSync(Long userId, DanmakuCreateDTO dto) {
        Danmaku row = toEntity(userId, dto);
        baseMapper.insert(row);
        return toVO(row);
    }

    /**
     * 异步路径：只发消息、不落库，VO 的 id/createdAt 与事件同源。
     * 同步发送失败时回退落库并复用同一 msgId：用户仍拿到 200、频控额度不白扣，
     * 而消费端按 msgId 幂等，即使消息最终还是到了 broker 也不会重复落库。
     */
    private DanmakuVO sendAsync(Long userId, DanmakuCreateDTO dto) {
        Danmaku row = toEntity(userId, dto);
        long msgId = IdWorker.getId();
        LocalDateTime sentAt = LocalDateTime.now().withNano(0);
        DanmakuEvent event = new DanmakuEvent(msgId, row.getContentId(), userId, row.getText(),
                row.getPlayTime(), row.getColor(), row.getMode(), sentAt, DanmakuEvent.CURRENT_VERSION);
        try {
            eventPublisher.publish(KafkaTopicConfig.TOPIC_DANMAKU,
                    String.valueOf(row.getContentId()), event);
        } catch (RuntimeException publishFailure) {
            log.error("[kafka] publish failed, fallback to sync insert: contentId={}, msgId={}",
                    row.getContentId(), msgId, publishFailure);
            //异步发送失败转为同步落库
            row.setId(msgId);
            row.setCreatedAt(sentAt);
            baseMapper.insert(row);
            return toVO(row);
        }
        return toVO(event);
    }

    /** 两个分支共用的校验与字段补全：异步路径不得绕过任何一条 */
    private Danmaku toEntity(Long userId, DanmakuCreateDTO dto) {
        Danmaku row = new Danmaku();
        row.setContentId(dto.getContentId());
        row.setUserId(userId);
        row.setText(normalizeText(dto.getText()));
        row.setPlayTime(requireNonNegativePlayTime(dto.getPlayTime()));
        row.setColor(resolveColor(dto.getColor()));
        row.setMode(resolveMode(dto.getMode()));
        return row;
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

    /** 异步路径的 VO 直接由事件映射：id 必须等于 msgId，createdAt 等于发送时间 */
    private DanmakuVO toVO(DanmakuEvent event) {
        DanmakuVO vo = new DanmakuVO();
        vo.setId(event.msgId());
        vo.setContentId(event.contentId());
        vo.setText(event.text());
        vo.setPlayTime(event.playTime());
        vo.setColor(event.color());
        vo.setMode(event.mode());
        vo.setCreatedAt(event.sentAt());
        return vo;
    }

    /**
     * 契约 3.6 / 3.7：内容不存在一律 2001。
     *
     * <p>
     * 为什么互动服务要问 content-service：弹幕挂在视频上，
     * 视频没了弹幕就是孤儿数据。而「跨库直查等于把服务边界拆掉」
     * （理由见 {@code InternalContentController} 的类注释）。
     * </p>
     *
     * <p>
     * ⚠️ 先频控还是先校验存在性：先校验存在性。多一次 Feign 调用只发生在
     * 「视频真不存在」时，那本来也不是高频路径；反过来会让恶意刷屏把
     * content-service 也打穿。
     * </p>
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
     * <p>
     * 为什么不先判再 trim：{@code "  "} 长度是 2，按长度检查会放行，
     * 存进去就是一条看不见的空白弹幕。
     * </p>
     */
    private String normalizeText(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty() || text.length() > DanmakuContract.MAX_TEXT_LENGTH) {
            throw new BusinessException(ErrorCode.DANMAKU_TOO_LONG);
        }
        return text;
    }

    private String resolveColor(String color) {
        return color == null || color.isBlank() ? DanmakuContract.DEFAULT_COLOR : color;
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