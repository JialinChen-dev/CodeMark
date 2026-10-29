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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Day32 幂等批量落库（红测试，H2 真表）。
 *
 * <p>Seam：{@code DanmakuMapper.insertIgnoreDuplicate(List<Danmaku>)}。
 * 只断言可观察结果（行数、内容是否被改写），不关心 SQL 写法。</p>
 *
 * <p>Oracle 来源：Day32 任务分解 §T3 —— 目标是「重复消息不报错、不产生重复行、
 * 也不改写已存在行」。H2 只用于验行数与内容；affected rows 的真实语义留给真机验收。</p>
 */
@SpringBootTest
class DanmakuIdempotentInsertRedTest {

    private static final long CONTENT_ID = 900L;

    @Autowired
    private DanmakuMapper danmakuMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(Danmaku.class);
    }

    @BeforeEach
    void clean() {
        jdbcTemplate.update("DELETE FROM danmaku WHERE content_id = ?", CONTENT_ID);
    }

    @Test
    @DisplayName("C3-1：一次批量插入 N 行，表里出现 N 行且不抛异常")
    void batchInsertWritesEveryRow() {
        int affected = invokeBatch(List.of(
                row(9001L, "第一条", LocalDateTime.of(2026, 10, 24, 12, 0, 0)),
                row(9002L, "第二条", LocalDateTime.of(2026, 10, 24, 12, 0, 1)),
                row(9003L, "第三条", LocalDateTime.of(2026, 10, 24, 12, 0, 2))));

        assertThat(rowCount()).isEqualTo(3);
        assertThat(affected).isEqualTo(3);
    }

    @Test
    @DisplayName("C3-2：批内夹一条已存在的 id，整批不报错；已有行内容不被改写")
    void duplicateInBatchIsSkippedWithoutOverwriting() {
        jdbcTemplate.update("INSERT INTO danmaku (id, content_id, user_id, text, play_time, color, mode, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                9001L, CONTENT_ID, 7L, "原始内容", new BigDecimal("1.00"), "#FFFFFF", 1,
                LocalDateTime.of(2026, 10, 24, 11, 0, 0), LocalDateTime.of(2026, 10, 24, 11, 0, 0));

        invokeBatch(List.of(
                row(9001L, "篡改内容", LocalDateTime.of(2026, 10, 24, 12, 0, 0)),
                row(9002L, "新内容一", LocalDateTime.of(2026, 10, 24, 12, 0, 1)),
                row(9003L, "新内容二", LocalDateTime.of(2026, 10, 24, 12, 0, 2))));

        assertThat(rowCount()).isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT text FROM danmaku WHERE id = ?", String.class, 9001L))
                .as("幂等分支必须是 no-op，不能把重复消息当成一次覆盖更新")
                .isEqualTo("原始内容");
    }

    private int invokeBatch(List<Danmaku> rows) {
        Method method;
        try {
            method = DanmakuMapper.class.getMethod("insertIgnoreDuplicate", List.class);
        } catch (NoSuchMethodException e) {
            fail("尚未实现：DanmakuMapper.insertIgnoreDuplicate(List<Danmaku>)");
            return 0;
        }
        try {
            return (Integer) method.invoke(danmakuMapper, rows);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        } catch (InvocationTargetException e) {
            Throwable target = e.getTargetException();
            if (target instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new AssertionError(target);
        }
    }

    private long rowCount() {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM danmaku WHERE content_id = ?", Long.class, CONTENT_ID);
        return count == null ? 0L : count;
    }

    private static Danmaku row(long id, String text, LocalDateTime createdAt) {
        Danmaku row = new Danmaku();
        row.setId(id);
        row.setContentId(CONTENT_ID);
        row.setUserId(7L);
        row.setText(text);
        row.setPlayTime(new BigDecimal("12.35"));
        row.setColor("#FFFFFF");
        row.setMode((byte) 1);
        row.setCreatedAt(createdAt);
        row.setUpdatedAt(createdAt);
        return row;
    }
}
