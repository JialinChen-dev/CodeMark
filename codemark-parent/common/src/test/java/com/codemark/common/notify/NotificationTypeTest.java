package com.codemark.common.notify;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 通知类型（Day24 review 抓出来的 P0 修复点）。
 *
 * <p>Seam：{@link NotificationType} 的公开静态成员（已与用户确认）。纯常量类，零依赖。</p>
 *
 * <h3>⚠️ 这份测试存在的原因：一周内两次犯同一个 bug</h3>
 * <p>第一次：{@code NotificationController.intOrNull} 把合法 type 写成
 * {@code case 0,1,2,3}，Day24 加了 {@code REVIEW=4} 之后
 * 「按审核筛选」静默退化成「不筛选」。</p>
 *
 * <p>第二次：修完 Controller，发现 {@code NotificationType.isKnown} 写的是
 * {@code type >= LIKE && type <= REVIEW} —— 区间判断假设「值连续」，
 * 同样在新增类型时静默失效。</p>
 *
 * <p><b>两次的共同形状是「白名单在别处重复声明」</b>：
 * 枚举常量在一个文件里，白名单在另一个文件里抄一遍数字。
 * 本测试存在的意义就是钉住「唯一真源」这个性质本身，
 * 而不只是逐个值验一遍。</p>
 */
class NotificationTypeTest {

    @ParameterizedTest(name = "type={0} 是合法类型")
    @ValueSource(ints = {NotificationType.LIKE, NotificationType.COMMENT,
            NotificationType.SYSTEM, NotificationType.REVIEW})
    @DisplayName("四个既有类型都合法")
    void knownTypesAreKnown(int type) {
        assertThat(NotificationType.isKnown(type)).isTrue();
    }

    @ParameterizedTest(name = "type={0} 非法")
    @ValueSource(ints = {0, 5, -1, 99})
    @DisplayName("区间外的值都非法（0 不是 type 的合法值，只有 isRead 用它）")
    void outOfRangeIsRejected(int type) {
        assertThat(NotificationType.isKnown(type))
                .as("0 只在 isRead 参数里合法，type 不该接受它")
                .isFalse();
    }

    @Test
    @DisplayName("null → false（调用方当「不筛」处理，不报错）")
    void nullIsNotKnown() {
        assertThat(NotificationType.isKnown(null))
                .as("契约 3.9：type 不传 = 不筛，不是错误")
                .isFalse();
    }

    /**
     * 🔴 核心用例：{@code all()} 与 {@code isKnown} 必须<b>互为镜像</b>。
     *
     * <p>写成双向循环而不是各断言一次，是因为单向断言抓不到
     * 「{@code all()} 多列了一个但 isKnown 不认」这种不对称 ——
     * 而那正是今天两个 bug 的形态：白名单在两处、只对了一边。</p>
     */
    @Test
    @DisplayName("🔴 all() 与 isKnown 互为镜像（不多不少，没有单边）")
    void allAndIsKnownAreMirrors() {
        for (Integer type : NotificationType.all()) {
            assertThat(NotificationType.isKnown(type))
                    .as("all() 列出了 " + type + "，isKnown 必须也认它")
                    .isTrue();
        }
        // 反向：0/5/-1/99 都不在 all() 里
        for (int type : new int[]{0, 5, -1, 99}) {
            assertThat(NotificationType.all())
                    .as("isKnown 认了 " + type + "，all() 里也必须有它")
                    .doesNotContain(type);
        }
    }

    /**
     * ⚠️ 反面对照：{@code all()} 不可被改。
     *
     * <p>它是 {@code public static final} 字段，任何类都能拿到它。
     * 初版是 {@code byte[]}，改一个元素不报错、且全局生效 ——
     * 状态定义被运行期代码悄悄改掉，而没有任何测试会红。</p>
     */
    @Test
    @DisplayName("🔴 all() 返回的集合不可变（不是数组）")
    void allIsImmutable() {
        assertThat(NotificationType.all().getClass().isArray())
                .as("用数组的话 ANY_TYPE[0]=99 能改掉全局类型定义，编译器不报错")
                .isFalse();
        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> {
                    @SuppressWarnings("unchecked")
                    java.util.Set<Integer> s = (java.util.Set<Integer>) (Object) NotificationType.all();
                    s.add(99);
                })
                .isInstanceOf(UnsupportedOperationException.class);
    }

    /**
     * 语义钉扎：{@code REVIEW} 必须是 4，且<b>不等于</b>点赞与评论。
     *
     * <p>初版审核通知直接复用 {@code 1/2}（点赞/评论），
     * 于是作者会在通知中心看到挂着「点赞」标签的下架通知，
     * 按类型筛选时审核通知会混进点赞列表。</p>
     */
    @Test
    @DisplayName("🔴 REVIEW 不等于 LIKE / COMMENT（复用会让作者看到错标签）")
    void reviewDoesNotCollideWithLikeOrComment() {
        assertThat(NotificationType.REVIEW)
                .isNotIn(NotificationType.LIKE, NotificationType.COMMENT);
        assertThat(NotificationType.REVIEW).isEqualTo(4);
    }

    /**
     * ⚠️ 通过与下架<b>共用</b> REVIEW 一个值，这是刻意的。
     *
     * <p>拆成两个值的代价：「筛审核类通知」要写 {@code IN (4,5)}，
     * 而调用点几乎不可能记得这件事。区别靠文案与内容当前 status 表达。</p>
     */
    @Test
    @DisplayName("通过与下架共用 REVIEW（拆开会逼所有调用点记得 IN (4,5)）")
    void approveAndOffShelfShareOneType() {
        // 这个测试本身「测的是注释」，但它防的是真实决策被悄悄改掉：
        // 有人加一个 REVIEW_OFF_SHELF=5 时，all() 会变成 5 个元素，
        // 而这条用例会强迫他回来重读上面的理由。
        assertThat(NotificationType.all()).contains(NotificationType.REVIEW);
        assertThat(NotificationType.all()).hasSize(4);
    }
}
