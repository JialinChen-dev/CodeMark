package com.codemark.content.dto;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.utils.UserContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 契约 1.9 的三态判定（api.md 1.9 的 {@code userId} 参数与可见性规则）。
 *
 * <p>这是整个 1.9 里<b>唯一有安全含义</b>的逻辑：判定错了就会把别人的
 * 待审核投稿翻出来。所以它被单独拎成一个纯函数、用最快的反馈圈覆盖全部边界，
 * 不受 Spring 上下文启动成本拖累。</p>
 *
 * <p><b>为什么在这里断言 status 就等于断言 SQL</b>：判定层的输出就是要进
 * SQL 的参数。本类断言 {@code status() == 1}，等价于断言「越权拦截发生在
 * SQL 层」—— 如果哪天有人把它改成「先查全部再在内存里过滤」，这里不会红，
 * 但切片 2 的「total 与 records 一致」那条会红。两层一起才钉得住。</p>
 */
class MineContentsQueryTest {

    private static final long ME = 1001L;
    private static final long OTHER = 2002L;

    private static UserContext user(Long id) {
        UserContext ctx = new UserContext();
        ctx.setUserid(id);
        return ctx;
    }

    @Nested
    @DisplayName("看自己：不传 userId，或 userId 就是自己")
    class ViewingSelf {

        @Test
        @DisplayName("已登录且不传 userId → 查自己，status 原样生效")
        void omittedUserIdFallsBackToLoginUser() {
            MineContentsQuery q = MineContentsQuery.resolve(user(ME), null, "0");

            assertThat(q.authorId()).isEqualTo(ME);
            assertThat(q.status()).isEqualTo(0);
        }

        @Test
        @DisplayName("匿名且不传 userId → 401（没有「我的」可言）")
        void anonymousWithoutUserIdIsRejected() {
            assertThatThrownBy(() -> MineContentsQuery.resolve(null, null, null))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode())
                    .isEqualTo(ErrorCode.UNAUTHORIZED.getCode());
        }

        @Test
        @DisplayName("userId 传自己 → 等同不传，status 仍生效")
        void ownUserIdBehavesLikeOmitted() {
            MineContentsQuery q = MineContentsQuery.resolve(user(ME), String.valueOf(ME), "2");

            assertThat(q.authorId()).isEqualTo(ME);
            assertThat(q.status()).isEqualTo(2);
        }

        @Test
        @DisplayName("不传 status → null（= 全部状态 0/1/2，不是默认已发布）")
        void omittedStatusMeansAll() {
            MineContentsQuery q = MineContentsQuery.resolve(user(ME), null, null);

            assertThat(q.status()).isNull();
        }
    }

    @Nested
    @DisplayName("看别人：强制只给已发布")
    class ViewingOthers {

        @ParameterizedTest(name = "请求 status={0} 也必须被强制成 1")
        @ValueSource(strings = {"0", "2"})
        @NullAndEmptySource
        @DisplayName("无论请求什么 status，看别人都只给已发布")
        void anyStatusIsOverriddenToPublished(String requestedStatus) {
            MineContentsQuery q = MineContentsQuery.resolve(user(ME), String.valueOf(OTHER), requestedStatus);

            assertThat(q.authorId()).isEqualTo(OTHER);
            assertThat(q.status()).isEqualTo(MineContentsQuery.STATUS_PUBLISHED);
        }

        @Test
        @DisplayName("看别人时 status 越界仍是 400：「忽略」只覆盖合法值，不覆盖无效请求")
        void outOfRangeStatusIsStillRejected() {
            assertThatThrownBy(() -> MineContentsQuery.resolve(user(ME), String.valueOf(OTHER), "3"))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode())
                    .isEqualTo(ErrorCode.PARAM_INVALID.getCode());
        }

        @Test
        @DisplayName("匿名看别人的公开主页 → 允许（契约要求不登录也能看）")
        void anonymousCanViewOthersPublished() {
            MineContentsQuery q = MineContentsQuery.resolve(null, String.valueOf(OTHER), "0");

            assertThat(q.authorId()).isEqualTo(OTHER);
            assertThat(q.status()).isEqualTo(MineContentsQuery.STATUS_PUBLISHED);
        }

        @Test
        @DisplayName("匿名传自己 id 是不可能的：未登录时任何 userId 都当别人处理")
        void anonymousWithAnyUserIdIsTreatedAsOthers() {
            MineContentsQuery q = MineContentsQuery.resolve(null, String.valueOf(ME), null);

            assertThat(q.authorId()).isEqualTo(ME);
            assertThat(q.status()).isEqualTo(MineContentsQuery.STATUS_PUBLISHED);
        }
    }

    @Nested
    @DisplayName("参数校验：主体参数非法必须 400，不能「当未传」")
    class ParamValidation {

        @Test
        @DisplayName("userId 非数字 → 400（当未传会静默变成「看我自己的」）")
        void nonNumericUserIdIsRejected() {
            assertThatThrownBy(() -> MineContentsQuery.resolve(user(ME), "abc", null))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode())
                    .isEqualTo(ErrorCode.PARAM_INVALID.getCode());
        }

        @ParameterizedTest(name = "status={0} → 400")
        @ValueSource(strings = {"3", "-1", "abc"})
        @DisplayName("status 只能是 0/1/2，其他一律 400（它是封闭枚举，不是开放字典）")
        void statusOutsideEnumIsRejected(String rawStatus) {
            assertThatThrownBy(() -> MineContentsQuery.resolve(user(ME), null, rawStatus))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode())
                    .isEqualTo(ErrorCode.PARAM_INVALID.getCode());
        }

        @Test
        @DisplayName("空白 userId 当未传（不是 400）—— 与分页参数同一口径")
        void blankUserIdMeansOmitted() {
            MineContentsQuery q = MineContentsQuery.resolve(user(ME), "   ", "1");

            assertThat(q.authorId()).isEqualTo(ME);
        }
    }
}
