package com.codemark.interaction.service;

import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.feign.UserFeignClient;
import com.codemark.common.result.Result;
import com.codemark.interaction.service.impl.CommentAssembler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

/**
 * Day27：{@link CommentAssembler} 的「昵称必非空白」不变量。
 *
 * <h3>为什么这些用例非写不可</h3>
 * <p>它们防的是一个<b>已经真实发生过的 bug</b>：
 * 用户 {@code test4}（{@code nickname IS NULL}）被回复时，
 * {@code replyUserNickname} 为 {@code null}，前端 {@code v-if} 判假 →
 * <b>「回复 @某人」的箭头整块消失</b>。</p>
 *
 * <p>⚠️ <b>这个 bug 的隐蔽之处在于它只影响一部分回复</b>：
 * 回复昵称正常的人时箭头在，回复那几个无名账号时箭头不在。
 * 所以「大部分场景是好的」不能作为「没问题」的证据 ——
 * 必须有一条专门用<b>空昵称</b>做输入的用例把这条路径钉死。</p>
 *
 * <p>⚠️ 另外，库里那 4 个空昵称账号是<b>真实数据</b>，不是构造出来的边界值 ——
 * 如果只用「昵称正常」的假数据写测试，这类 bug 永远不会被发现。</p>
 */
@ExtendWith(MockitoExtension.class)
class CommentAssemblerNicknameTest {

    /** 库里真实存在的空昵称账号（test4）。19 位，与真实 userId 同规格。 */
    private static final long NULL_NICKNAME_USER = 2109148699565703169L;
    private static final long NORMAL_USER = 1990000000000000001L;

    @Mock
    private UserFeignClient userFeignClient;

    @InjectMocks
    private CommentAssembler assembler;

    private static UserBriefVO brief(Long id, String nickname) {
        UserBriefVO vo = new UserBriefVO();
        vo.setId(id);
        vo.setNickname(nickname);
        vo.setAvatar(null);
        return vo;
    }

    @Test
    @DisplayName("🔴 对端返回 nickname=null 时必须兜底 —— 这条不通，回复箭头就会消失")
    void nullNicknameIsReplacedWithPlaceholder() {
        // 对端确实返回了 null 昵称（这正是 user-service 旧版本的行为）
        when(userFeignClient.getBriefs(anyList())).thenReturn(Result.success(List.of(
                brief(NULL_NICKNAME_USER, null),
                brief(NORMAL_USER, "测试管理员"))));

        Map<Long, UserBriefVO> byId = assembler.byIds(List.of(NULL_NICKNAME_USER, NORMAL_USER));

        String placeholder = byId.get(NULL_NICKNAME_USER).getNickname();
        assertThat(placeholder)
                .as("replyUserNickname 靠它非空，前端才画得出箭头；为 null 时箭头整块消失")
                .isNotNull().isNotBlank();
        assertThat(placeholder).as("兜底文案带 id，避免多个无名账号在评论区重名")
                .isEqualTo("用户" + NULL_NICKNAME_USER);
        assertThat(byId.get(NORMAL_USER).getNickname())
                .as("正常昵称不能被兜底逻辑改写")
                .isEqualTo("测试管理员");
    }

    @Test
    @DisplayName("空串与纯空白同样要兜 —— 兜 null 不兜空串是半吊子修法")
    void blankNicknameIsAlsoReplaced() {
        when(userFeignClient.getBriefs(anyList())).thenReturn(Result.success(List.of(
                brief(1L, ""),
                brief(2L, "   "))));

        Map<Long, UserBriefVO> byId = assembler.byIds(List.of(1L, 2L));

        assertThat(byId.get(1L).getNickname()).as("空串必须兜底").isNotBlank();
        assertThat(byId.get(2L).getNickname()).as("纯空白必须兜底").isNotBlank();
    }

    @Test
    @DisplayName("用户查不到时兜底，且 user 字段非 null")
    void unknownUserGetsPlaceholder() {
        when(userFeignClient.getBriefs(anyList())).thenReturn(Result.success(List.of()));

        Map<Long, UserBriefVO> byId = assembler.byIds(List.of(NULL_NICKNAME_USER));

        UserBriefVO vo = byId.get(NULL_NICKNAME_USER);
        assertThat(vo).as("查不到用户不能让 user 变成 null，前端会直接崩").isNotNull();
        assertThat(vo.getNickname()).isNotBlank();
        assertThat(vo.getId()).isEqualTo(NULL_NICKNAME_USER);
    }

    @Test
    @DisplayName("user-service 整体不可用时全部兜底 —— 评论区不能打不开")
    void feignFailureDegradesToPlaceholder() {
        when(userFeignClient.getBriefs(anyList())).thenThrow(new RuntimeException("connection refused"));

        Map<Long, UserBriefVO> byId = assembler.byIds(List.of(NULL_NICKNAME_USER, NORMAL_USER));

        // 一个旁路数据源挂掉，评论列表仍然要能返回 —— 只损失昵称字段本身
        assertThat(byId).hasSize(2);
        assertThat(byId.get(NULL_NICKNAME_USER).getNickname()).isNotBlank();
        assertThat(byId.get(NORMAL_USER).getNickname()).isNotBlank();
    }

    @Test
    @DisplayName("对端返回 null 元素或 null id 时跳过，不让 toMap 因 null 键炸掉")
    void nullElementsAreSkipped() {
        // Feign 反序列化出脏数据时可能混进 null；用 toMap 收 null 键会直接 NPE
        when(userFeignClient.getBriefs(anyList())).thenReturn(Result.success(java.util.Arrays.asList(
                brief(NORMAL_USER, "测试管理员"), null, brief(null, "无 id"))));

        Map<Long, UserBriefVO> byId = assembler.byIds(List.of(NORMAL_USER, 999L));

        assertThat(byId.get(NORMAL_USER).getNickname()).isEqualTo("测试管理员");
        assertThat(byId.get(999L))
                .as("要不到的 id 仍需占位，否则 CommentVO.user 会是 null")
                .isNotNull();
    }
}
