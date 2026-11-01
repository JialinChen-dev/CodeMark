 package com.codemark.interaction.messaging;

import com.codemark.common.messaging.KafkaJsonCodec;
import com.codemark.interaction.config.KafkaTopicConfig;
import com.codemark.interaction.dto.DanmakuContract;
import com.codemark.interaction.dto.DanmakuMode;
import com.codemark.interaction.entity.Danmaku;
import com.codemark.interaction.mapper.DanmakuMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Day32 弹幕异步落库的消费端（契约 3.7 的服务端后半段）。
 *
 * <p>顺序是固定的四步：<b>解析 → 校验 → 批量落库 → 提交 offset</b>。
 * 任何一步失败都不提交：宁可让 Kafka 重投，也不能出现「offset 已提交、行没落库」——
 * 那是一条消息永久消失，而且日志里看不出丢的是哪条。</p>
 *
 * <p>与发送侧的边界：消费端<b>只落库</b>。不广播（广播仍在发送侧，
 * 否则同一条弹幕会被推两次）、不查 content-service（发送侧已经校验过内容存在，
 * 这里再问一次等于把消费线程挂在对端超时上）、不动 {@code DanmakuService}。</p>
 *
 * <p>开关与生产者同源（{@code codemark.kafka.enabled}）：关闭时不装配 bean、不连 broker，
 * 既有同步路径零影响。</p>
 */
@Component
@ConditionalOnProperty(name = "codemark.kafka.enabled", havingValue = "true")
public class DanmakuEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(DanmakuEventConsumer.class);

    private final DanmakuMapper danmakuMapper;

    public DanmakuEventConsumer(DanmakuMapper danmakuMapper) {
        this.danmakuMapper = danmakuMapper;
    }

    /**
     * 批量监听入口。
     *
     * <p>{@code groupId} 引用 {@code spring.kafka.consumer.group-id} 而不是写字面量 ——
     * 组名只有一个来源（{@code KAFKA_GROUP}），注解里再写一遍就会漂移。
     * 不指定 {@code containerFactory}：用 Boot 全局 listener 配置（batch + manual）。</p>
     *
     * <p>整个方法<b>不写 try-catch</b>：解析失败与落库失败都要抛给容器，
     * 由默认错误处理器重试/记录。把 {@code ack.acknowledge()} 放进 catch 或 finally
     * 等于「失败也确认」，是这条链路唯一能造成数据丢失的写法。</p>
     */
    @KafkaListener(topics = KafkaTopicConfig.TOPIC_DANMAKU,
            groupId = "${spring.kafka.consumer.group-id}")
    public void onDanmakuBatch(List<ConsumerRecord<String, String>> records, Acknowledgment ack) {
        // 空批无需提交：没有 offset 可确认，ack 一次只是多一次无意义的 commit 往返
        if (records.isEmpty()) {
            return;
        }
        List<Danmaku> rows = new ArrayList<>(records.size());
        for (ConsumerRecord<String, String> record : records) {
            rows.add(toEntity(KafkaJsonCodec.decode(record.value(), DanmakuEvent.class)));
        }
        int inserted = danmakuMapper.insertIgnoreDuplicate(rows);
        if (inserted == 0) {
            // 整批全部命中幂等不一定是好事：可能是重复投递，也可能是上游在反复重试同一条坏消息。
            // 没有这条 warn，幂等会把真实故障一起吞掉。
            // ⚠️ 判据依赖 MySQL 对 ODKU 的 no-op 行返回 0。Connector/J 的 useAffectedRows 会影响
            // no-op 行的返回值（CLIENT_FOUND_ROWS 下返回 1），真库上这个分支可能永不触发 ——
            // 已列入 T7 真机验收项，不得在验证前假定它生效。
            ConsumerRecord<String, String> first = records.get(0);
            ConsumerRecord<String, String> last = records.get(records.size() - 1);
            // 批可能跨分区：首末位点必须各自带分区，写「partition=0 offset=a..b」会指错分区
            log.warn("[danmaku] 整批 {} 条全部命中幂等（影响行数 0），疑似重复投递：first={}-{}, last={}-{}",
                    rows.size(), first.partition(), first.offset(), last.partition(), last.offset());
        }
        // ★ 只在落库成功之后提交
        ack.acknowledge();
    }

    /**
     * 事件 → 实体。
     *
     * <p>{@code createdAt}/{@code updatedAt} 都取 {@code sentAt}：库里记的必须是
     * 「用户发出的时间」，不是「消费者落库的时间」—— 后者在积压时会整体偏移几分钟，
     * 前端按 play_time 播放就对不上了。</p>
     */
    private Danmaku toEntity(DanmakuEvent event) {
        // 版本校验
        requireKnownVersion(event);
        //非空字段校验
        requireCompleteFields(event);
        Danmaku row = new Danmaku();
        row.setId(event.msgId());
        row.setContentId(event.contentId());
        row.setUserId(event.userId());
        row.setText(normalizeText(event.text()));
        row.setPlayTime(requireNonNegativePlayTime(event.playTime()));
        row.setColor(event.color() == null || event.color().isBlank()
                ? DanmakuContract.DEFAULT_COLOR : event.color());
        row.setMode(resolveMode(event.mode()));
        row.setCreatedAt(event.sentAt());
        row.setUpdatedAt(event.sentAt());
        return row;
    }

    /**
     * 版本不认识就拒绝，不做「尽力解析」：用旧规则猜新消息的字段，
     * 猜错的结果是一条悄悄写坏的弹幕，比直接失败难查得多。
     */
    private void requireKnownVersion(DanmakuEvent event) {
        if (event.version() != DanmakuEvent.CURRENT_VERSION) {
            throw new IllegalArgumentException(
                    "不认识的弹幕事件版本：" + event.version() + "，当前支持 " + DanmakuEvent.CURRENT_VERSION);
        }
    }

    private void requireCompleteFields(DanmakuEvent event) {
        if (event.msgId() == null || event.contentId() == null || event.userId() == null
                || event.text() == null || event.playTime() == null || event.sentAt() == null) {
            throw new IllegalArgumentException("弹幕事件缺必填字段：msgId=" + event.msgId()
                    + ", contentId=" + event.contentId() + ", userId=" + event.userId());
        }
    }

    /**
     * 与发送侧同口径：先 trim 再判长度，{@code "  "} 不能当成一条看不见的弹幕落库。
     * 长度上下界取自 {@link DanmakuContract}，不在这里另写一份（漂移点 P11）。
     * 消费端必须自己再校验一遍：{@code @Valid} 只在 HTTP 入口生效，这条路径不经 Web。
     */
    private String normalizeText(String raw) {
        String text = raw.trim();
        if (text.isEmpty() || text.length() > DanmakuContract.MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException("弹幕文本长度非法：" + raw.length());
        }
        return text;
    }

    private BigDecimal requireNonNegativePlayTime(BigDecimal playTime) {
        if (playTime.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("playTime 不能为负：" + playTime);
        }
        return playTime;
    }

    /** 与发送侧同口径：null 取默认模式，非法值拒绝而不是静默改成滚动 */
    private Byte resolveMode(Byte mode) {
        if (!DanmakuMode.isValid(mode)) {
            throw new IllegalArgumentException("非法弹幕模式：" + mode);
        }
        return mode == null ? DanmakuMode.defaultMode().getCode() : mode;
    }
}
