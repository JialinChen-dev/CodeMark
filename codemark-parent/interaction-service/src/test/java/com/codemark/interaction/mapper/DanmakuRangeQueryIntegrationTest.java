package com.codemark.interaction.mapper;

import com.codemark.interaction.entity.Danmaku;
import com.codemark.interaction.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 契约 3.6 / 3.6.1：历史弹幕按时间区间查询。
 *
 * <p>Seam：{@link DanmakuMapper} 的区间查询。H2 真表（MODE=MySQL），
 * 断言落在真实返回的集合上。</p>
 *
 * <p>为什么这层不能用 Mockito 验：区间查询的三个关键性质全在 SQL 里 ——
 * <b>闭区间端点</b>（{@code BETWEEN} 含两端）、<b>按时间排序</b>（前端按序渲染）、
 * <b>大区间退化成全量</b>（性能上限）。mock 掉 mapper，这三条一条都测不到。</p>
 */
@SpringBootTest
class DanmakuRangeQueryIntegrationTest {

    private static final long CONTENT_ID = 700L;
    /** 另一个视频：只用来验证 content_id 过滤，它自己的弹幕不该出现在任何结果里 */
    private static final long OTHER_CONTENT_ID = 701L;

    @Autowired
    private DanmakuMapper danmakuMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(Danmaku.class);
    }

@BeforeEach
void seed() {
        // 清理要带上另一个视频的那行，否则它会带着主键 99 撞下一个用例
        jdbcTemplate.update("DELETE FROM danmaku WHERE content_id IN (?, ?)", CONTENT_ID, OTHER_CONTENT_ID);
        // 刻意包含边界值 0 / 60 / 120 和区间外的负值（0 之前）与 200
        seed(1, "0.00");
        seed(2, "30.50");
        seed(3, "59.99");
        seed(4, "60.00");   // 60 秒段的闭区间上端
        seed(5, "120.00");
        seed(6, "200.00");
        // 另一个视频的弹幕：验证 content_id 过滤生效，不该混进来
        jdbcTemplate.update("INSERT INTO danmaku (id, content_id, user_id, text, play_time, color, mode, "
                        + "created_at, updated_at) VALUES (99, 701, 1, '别的视频', 30.00, '#FFFFFF', 1, "
                        + "'2026-10-05 10:00:00', '2026-10-05 10:00:00')");
    }

    @Test
    @DisplayName("闭区间：start 与 end 两端都包含（契约 3.6 明确「闭区间」）")
    void rangeIsClosedOnBothEnds() {
        List<Danmaku> rows = danmakuMapper.selectByContentIdAndRange(CONTENT_ID, bd("0"), bd("60"));

        // 期望含 play_time = 0.00 与 60.00 两条。若写成半开区间 [0,60)，这里会少一条。
        assertThat(rows).extracting(Danmaku::getPlayTime)
                .containsExactlyInAnyOrder(
                        new BigDecimal("0.00"), new BigDecimal("30.50"),
                        new BigDecimal("59.99"), new BigDecimal("60.00"));
    }

    @Test
    @DisplayName("只取本视频的弹幕（content_id 过滤生效）")
    void filtersByContentId() {
        List<Danmaku> rows = danmakuMapper.selectByContentIdAndRange(CONTENT_ID, bd("0"), bd("360"));

        assertThat(rows).extracting(Danmaku::getContentId).containsOnly(CONTENT_ID);
    }

    @Test
    @DisplayName("按 play_time 升序返回（前端按序渲染，乱序会逼它每次都排序）")
    void orderedByPlayTime() {
        List<Danmaku> rows = danmakuMapper.selectByContentIdAndRange(CONTENT_ID, bd("0"), bd("360"));

        assertThat(rows).extracting(Danmaku::getPlayTime)
                .containsExactly(new BigDecimal("0.00"), new BigDecimal("30.50"),
                        new BigDecimal("59.99"), new BigDecimal("60.00"),
                        new BigDecimal("120.00"), new BigDecimal("200.00"));
    }

    @Test
    @DisplayName("区间外的一条都不返回")
    void excludesOutOfRange() {
        List<Danmaku> rows = danmakuMapper.selectByContentIdAndRange(CONTENT_ID, bd("61"), bd("119"));

        assertThat(rows).isEmpty();
    }

    @Test
    @DisplayName("契约 3.6.1：60 秒标准段 —— 返回条数就是该段实际条数，不截断不报错")
    void standardSixtySecondSegment() {
        // 段大小是前端策略，服务端始终只做「一次区间查询」。
        // 这个用例锁住：服务端不认识「段」，也就不会因为段边界做任何特殊处理。
        List<Danmaku> rows = danmakuMapper.selectByContentIdAndRange(CONTENT_ID, bd("0"), bd("60"));

        assertThat(rows).hasSize(4);
    }

    @Test
    @DisplayName("契约 3.6.1：end 超长（超过最后一条）按实际数据返回，不报错不补空")
    void endBeyondDataReturnsWhatExists() {
        List<Danmaku> rows = danmakuMapper.selectByContentIdAndRange(CONTENT_ID, bd("0"), bd("99999"));

        assertThat(rows).hasSize(6);
    }

    @Test
    @DisplayName("小数精度保留到分（decimal(10,2)，亚秒级定位需要）")
    void keepsDecimalPrecision() {
        Danmaku row = danmakuMapper.selectByContentIdAndRange(CONTENT_ID, bd("30"), bd("31")).get(0);

        assertThat(row.getPlayTime()).isEqualByComparingTo("30.50");
        assertThat(row.getText()).isEqualTo("弹幕30.50");
    }

    /** 字面量转BigDecimal：区间端点必须是小数，play_time 是 decimal(10,2) */
    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    private void seed(long id, String playTime) {
        jdbcTemplate.update("INSERT INTO danmaku (id, content_id, user_id, text, play_time, color, mode, "
                        + "created_at, updated_at) VALUES (?, ?, 1, ?, ?, '#FFFFFF', 1, "
                        + "'2026-10-05 10:00:00', '2026-10-05 10:00:00')",
                id, CONTENT_ID, "弹幕" + playTime, new BigDecimal(playTime));
    }
}