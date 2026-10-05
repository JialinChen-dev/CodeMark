package com.codemark.interaction.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.result.Result;
import com.codemark.interaction.dto.DanmakuCreateDTO;
import com.codemark.interaction.dto.DanmakuVO;
import com.codemark.interaction.entity.Danmaku;
import com.codemark.interaction.service.impl.DanmakuRateLimiter;
import com.codemark.interaction.mapper.DanmakuMapper;
import com.codemark.interaction.service.impl.DanmakuServiceImpl;
import com.codemark.interaction.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day19 发送弹幕（契约 3.7）。
 *
 * <p>Seam：{@link DanmakuServiceImpl#send}。</p>
 *
 * <p>核心断言是<b>默认值与长度边界</b>：契约说 color 默认 #FFFFFF、mode 默认 1、
 * text 1–64 字符。这些都是「前端不传就该有值」的行为，
 * 漏一个的表现是前端拿到 null 然后渲染成黑字或无模式。</p>
 */
@ExtendWith(MockitoExtension.class)
class DanmakuServiceImplTest {

    private static final long USER_ID = 7L;

    @Mock
    private DanmakuMapper danmakuMapper;

    @Mock
    private DanmakuRateLimiter rateLimiter;

    @Mock
    private ContentFeignClient contentFeignClient;

    private DanmakuServiceImpl service;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(Danmaku.class);
    }

    @BeforeEach
    void injectBaseMapper() {
        service = new DanmakuServiceImpl(rateLimiter, contentFeignClient);
        ReflectionTestUtils.setField(service, "baseMapper", danmakuMapper);
        // 存在性校验（契约 3.6/3.7 的 2001）：默认「内容存在」，
        // 不替每个用例设一遍 —— 只有专门测「不存在」的那条才改这个桩
        lenient().when(contentFeignClient.contentExists(anyLong()))
                .thenReturn(Result.success(Boolean.TRUE));
    }

    @Test
    @DisplayName("正常发送：color / mode 未传时补默认值")
    void appliesDefaults() {
        DanmakuCreateDTO dto = new DanmakuCreateDTO();
        dto.setContentId(700L);
        dto.setText("前方高能");
        dto.setPlayTime(new BigDecimal("12.35"));
        stubInsertReturningId(1001L);

        DanmakuVO saved = service.send(USER_ID, dto);

        assertThat(saved.getColor()).isEqualTo("#FFFFFF");
        assertThat(saved.getMode()).isEqualTo((byte) 1);
        assertThat(saved.getContentId()).isEqualTo(700L);
        assertThat(saved.getId()).isEqualTo(1001L);
    }

    @Test
    @DisplayName("显式传入的 color / mode 不被默认值覆盖")
    void keepsExplicitValues() {
        DanmakuCreateDTO dto = new DanmakuCreateDTO();
        dto.setContentId(700L);
        dto.setText("顶部弹幕");
        dto.setPlayTime(new BigDecimal("3.00"));
        dto.setColor("#FF0000");
        dto.setMode((byte) 2);
        stubInsertReturningId(1002L);

        DanmakuVO saved = service.send(USER_ID, dto);

        assertThat(saved.getColor()).isEqualTo("#FF0000");
        assertThat(saved.getMode()).isEqualTo((byte) 2);
    }

    @Test
    @DisplayName("契约 3.7：文本超 64 字符 → 3005，且不落库")
    void rejectsTooLongText() {
        DanmakuCreateDTO dto = new DanmakuCreateDTO();
        dto.setContentId(700L);
        dto.setText("字".repeat(65));
        dto.setPlayTime(new BigDecimal("1.00"));

        assertThatThrownBy(() -> service.send(USER_ID, dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.DANMAKU_TOO_LONG.getCode());

        verify(danmakuMapper, never()).insert(any());
    }

    @Test
    @DisplayName("边界：恰好 64 字符必须放行（≤64 不是 <64）")
    void acceptsExactly64Chars() {
        DanmakuCreateDTO dto = new DanmakuCreateDTO();
        dto.setContentId(700L);
        dto.setText("字".repeat(64));
        dto.setPlayTime(new BigDecimal("1.00"));
        stubInsertReturningId(1003L);

        assertThat(service.send(USER_ID, dto).getId()).isEqualTo(1003L);
    }

    @Test
    @DisplayName("契约 3.7：空白文本按 3005 拦（去掉首尾后为空）")
    void rejectsBlankText() {
        DanmakuCreateDTO dto = new DanmakuCreateDTO();
        dto.setContentId(700L);
        dto.setText("   ");
        dto.setPlayTime(new BigDecimal("1.00"));

        assertThatThrownBy(() -> service.send(USER_ID, dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.DANMAKU_TOO_LONG.getCode());
    }

    @Test
    @DisplayName("契约 3.7：playTime 为负 → 400（不是 3005，那是长度错误）")
    void rejectsNegativePlayTime() {
        DanmakuCreateDTO dto = new DanmakuCreateDTO();
        dto.setContentId(700L);
        dto.setText("正常");
        dto.setPlayTime(new BigDecimal("-1.00"));

        assertThatThrownBy(() -> service.send(USER_ID, dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.PARAM_INVALID.getCode());
    }

    @Test
    @DisplayName("契约 3.7：mode 非法（不在 1/2/3）→ 400，不静默改成 1")
    void rejectsUnknownMode() {
        DanmakuCreateDTO dto = new DanmakuCreateDTO();
        dto.setContentId(700L);
        dto.setText("正常");
        dto.setPlayTime(new BigDecimal("1.00"));
        dto.setMode((byte) 9);

        assertThatThrownBy(() -> service.send(USER_ID, dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.PARAM_INVALID.getCode());
    }

    /** 模拟 MyBatis-Plus 回填雪花 id（生产上是 ASSIGN_ID 策略） */
    private void stubInsertReturningId(Long id) {
        when(danmakuMapper.insert(any())).thenAnswer(invocation -> {
            invocation.<Danmaku>getArgument(0).setId(id);
            return 1;
        });
    }
}