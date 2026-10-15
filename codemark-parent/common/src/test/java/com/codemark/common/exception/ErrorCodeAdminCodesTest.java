package com.codemark.common.exception;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Day24：4xxx 后台管理错误码（契约 4.x）。
 *
 * <p>Seam：{@link ErrorCode}（枚举本身，纯逻辑）。</p>
 *
 * <h3>⚠️ 这份测试存在的唯一理由：业务码与 HTTP 码不能同名</h3>
 * <p>{@code FORBIDDEN} 的<b>业务码</b>是 4003，而它的<b>HTTP 状态码</b>是 403。
 * 这两件事被塞进同一个枚举成员里，于是就有了下面这个坑：</p>
 *
 * <pre>
 * 枚举名      FORBIDDEN          ← 看起来像 HTTP 403
 * 业务码      4003               ← 前端 messageOf(4003) 查的是这个
 * HTTP 状态   403                ← statusOf(4003) 返回的是这个
 * </pre>
 *
 * <p>写代码的人看到「FORBIDDEN」会自然地以为业务码是 403，
 * 然后前端按 403 去查文案表 → 查不到 → 落兜底文案「操作失败」，
 * 管理员看到的是一句毫无信息量的话。</p>
 *
 * <p>所以前端侧的对应常量被刻意改名成 {@code ADMIN_OPERATION_FORBIDDEN}
 * 而不是 {@code FORBIDDEN} —— 名字里必须能看出它是业务码。</p>
 */
class ErrorCodeAdminCodesTest {

    @Test
    @DisplayName("4001 乐观锁冲突 → HTTP 409，不是 400")
    void concurrentModificationMapsToConflict() {
        assertThat(ErrorCode.CONCURRENT_MODIFICATION.getCode()).isEqualTo(4001);
        // ⚠️ 用 400 的话前端只能弹「参数不合法，请检查」，
        // 管理员会一直重试同一个必然失败的请求 —— 而正确引导是「刷新后重试」。
        assertThat(ErrorCode.CONCURRENT_MODIFICATION.getHttpStatus())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(ErrorCode.CONCURRENT_MODIFICATION.getMessage())
                .as("文案要能直接引导用户下一步动作")
                .contains("刷新");
    }

    @Test
    @DisplayName("4002 参数校验失败 → HTTP 400")
    void validationErrorMapsToBadRequest() {
        assertThat(ErrorCode.VALIDATION_ERROR.getCode()).isEqualTo(4002);
        assertThat(ErrorCode.VALIDATION_ERROR.getHttpStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    /**
     * 🔴 这条是本文件里最要紧的一条。
     *
     * <p>{@code FORBIDDEN} 这个枚举名会让人以为业务码是 403，
     * 而实际是 4003。所以必须有一条断言把「业务码 ≠ 403」钉死，
     * 防止将来有人「顺手改成 403 保持一致」——
     * 那个改动会让前端已登记的 4003 文案失效，全部落兜底。</p>
     */
    @Test
    @DisplayName("🔴 4003 的业务码不是 403 —— 枚举名叫 FORBIDDEN，但业务码是 4003")
    void forbiddenBusinessCodeIsNotFourOhThree() {
        assertThat(ErrorCode.FORBIDDEN.getCode())
                .as("改成 403 会让前端 messageOf(4003) 查不到文案，全部落兜底")
                .isEqualTo(4003).isNotEqualTo(403);
        // 而它的 HTTP 状态码确实是 403 —— 两者刻意不同
        assertThat(ErrorCode.FORBIDDEN.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    /**
     * ⚠️ 反面对照：{@code ACCOUNT_DISABLED(1004)} 早就在枚举里了，
     * HTTP 状态也是 403 —— 所以「HTTP 403」对应着<b>两个</b>不同的业务码。
     *
     * <p>没有这条，就无法说明「为什么不能按 HTTP 码反查业务码」：
     * 403 可能是「账号被禁用」（登录时被拦）也可能是「不能禁用自己」
     * （后台操作被拒），两者要给的引导完全不同。</p>
     */
    @Test
    @DisplayName("HTTP 403 对应两个不同业务码，所以不能按 HTTP 码反查业务码")
    void httpForbiddenMapsToTwoDifferentBusinessCodes() {
        assertThat(ErrorCode.ACCOUNT_DISABLED.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(ErrorCode.FORBIDDEN.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(ErrorCode.ACCOUNT_DISABLED.getCode())
                .as("两者业务码必须不同，否则其中一个场景的文案会串")
                .isNotEqualTo(ErrorCode.FORBIDDEN.getCode());
    }

    /**
     * {@code statusOf} 必须走枚举而不是把 code 当 HTTP 码解析。
     *
     * <p>如果不查枚举，{@code statusOf(4001)} 会去
     * {@code HttpStatus.valueOf(4001)} 抛异常 → 落 500，
     * 于是「并发冲突」被报成「服务器内部错误」，
     * 前端不但拿不到 409，还会以为该重试。</p>
     */
    @Test
    @DisplayName("statusOf(4001) 走枚举得到 409，不会因 valueOf 失败落 500")
    void statusOfResolvesThroughEnum() {
        assertThat(ErrorCode.statusOf(4001)).isEqualTo(HttpStatus.CONFLICT);
        assertThat(ErrorCode.statusOf(4002)).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(ErrorCode.statusOf(4003)).isEqualTo(HttpStatus.FORBIDDEN);
    }

    /**
     * 未收录的 code 仍然有兜底行为（按 HTTP 语义解析，再回 500），
     * 这条在本次改动后<b>不能被破坏</b>：
     * 新增服务时忘了在 common 加码，不该让整个错误响应崩掉。
     */
    @Test
    @DisplayName("未收录的 code 仍走兜底（403 按 HTTP 语义解析，不落 500）")
    void unregisteredCodeStillFallsBack() {
        assertThat(ErrorCode.of(4999)).isNull();
        assertThat(ErrorCode.statusOf(403))
                .as("403 未收录时按 HTTP 语义解析成 FORBIDDEN")
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(ErrorCode.statusOf(4999))
                .as("既不在枚举也不是合法 HTTP 码 → 500，绝不静默返回 200")
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
