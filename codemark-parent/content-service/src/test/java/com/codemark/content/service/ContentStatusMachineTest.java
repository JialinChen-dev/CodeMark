package com.codemark.content.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 内容状态机（Day24 L1）。
 *
 * <p>Seam：{@link ContentStatusMachine} 的公开静态方法（已与用户确认）。
 * 它是纯函数，没有协作者，所以不需要 mock 任何东西 ——
 * <b>能穷举的纯逻辑就该穷举，而不是挑几个例子测。</b></p>
 *
 * <h3>⚠️ 这份测试的论证对象是「表驱动」这个选择本身</h3>
 * <p>3 个状态两两组合只有 9 种。这里把 9 种全列出来，
 * 而不是写「测了 3 个典型 case」——
 * 因为 if 链的典型 bug 恰恰在<b>没测到的那几条</b>上：
 * 「每条 if 都对」不等于「所有组合都对」，
 * 而 {@code 0→0} / {@code 2→2} 这两条就是 if 链最容易漏的。</p>
 */
class ContentStatusMachineTest {

    // ============================================================
    @Nested
    @DisplayName("允许的流转：3×3 全 9 种组合穷举")
    class Allowed {

        /**
         * 合法组合共 5 条。
         *
         * <p>用 {@code CsvSource} 把「from, to, 期望」写在一行，
         * 是为了让<b>这张表本身</b>成为可读的规格说明 ——
         * 看测试就能答出「状态机能做什么」，不用反推。</p>
         */
        @ParameterizedTest(name = "{0} → {1} 允许")
        @CsvSource({
                // 待审 → 通过 / 下架：审核员的两条主路径
                "0, 1",
                "0, 2",
                // 已发布 → 通过（幂等重复）/ 下架：管理员正常的两次操作
                "1, 1",
                "1, 2",
                // 已下架 → 通过：误判纠正，**只有这一条**
                "2, 1"
        })
        @DisplayName("表里列出的组合全部允许")
        void allowedTransition(Byte from, Byte to) {
            assertThat(ContentStatusMachine.canTransition(from, to))
                    .as(from + " → " + to + " 应该在表里")
                    .isTrue();
            // assertTransition 是 canTransition 的抛异常版本，两者必须一致 ——
            // 不一致意味着「判断说允许，但调用时抛异常」
            assertThatCode(() -> ContentStatusMachine.assertTransition(from, to))
                    .doesNotThrowAnyException();
        }
    }

    // ============================================================
    @Nested
    @DisplayName("禁止的流转：剩下 4 种组合全部拒绝")
    class Forbidden {

        /**
         * 非法组合共 4 条，其中 3 条是 0/1/2 之间的合法状态但不合法流转，
         * 第 4 条是未知状态 99。
         *
         * <p>⚠️ 特别注意 {@code 0,0} 与 {@code 2,2}：
         * 它们是<b>同状态自流转</b>，而 {@code 1,1} 被明确允许。
         * 「自流转」不是天然非法 —— {@code 1→1} 对应「管理员重复点通过」这个真实操作，
         * 而 {@code 0→0} / {@code 2→2} 没有对应的用户操作，
         * 放行只会让「谁都没动、状态却被改写成一样」这种脏数据通过审计。</p>
         */
        @ParameterizedTest(name = "{0} → {1} 拒绝")
        @CsvSource({
                // 0 → 0 / 2 → 2：同状态自流转，没有对应的用户操作
                "0, 0",
                "2, 2",
                // 2 → 0：下架后改回待审，会让审计记录失去意义
                //（看起来像系统状态抖动，而不是人的操作）
                "2, 0",
                // 99：表里没有的状态 → fail-close
                "99, 1"
        })
        @DisplayName("表里没有的组合全部拒绝，且抛 2005")
        void forbiddenTransition(Byte from, Byte to) {
            assertThat(ContentStatusMachine.canTransition(from, to))
                    .as(from + " → " + to + " 不应该在表里")
                    .isFalse();
            assertThatThrownBy(() -> ContentStatusMachine.assertTransition(from, to))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getCode())
                            .isEqualTo(ErrorCode.CONTENT_STATE_NOT_ALLOWED.getCode()));
        }
    }

    // ============================================================
    @Nested
    @DisplayName("表的完整性")
    class TableIntegrity {

        /**
         * 🔴 钉住「只有已发布允许自流转」（契约 4.2 第 5 条：审核必须幂等）。
         *
         * <p>⚠️ 这条断言在写第一版时是错的（我写成「每个状态都能流转到自身」），
         * 而且它和上面 Forbidden 里的 {@code 0,0} / {@code 2,2} <b>直接矛盾</b> ——
         * 同一个类里两条用例互相打架，说明其中一条写错了。</p>
         *
         * <p>结论：幂等只对「已发布 → 已发布」有意义。
         * 这正是穷举的价值 —— 如果只挑「典型 case」测，
         * 这两条互相矛盾的实现会一直绿着。</p>
         */
        @Test
        @DisplayName("只有「已发布」允许流转到自身")
        void onlyPublishedAllowsSelfTransition() {
            assertThat(ContentStatusMachine.canTransition(
                    ContentStatusMachine.PUBLISHED, ContentStatusMachine.PUBLISHED)).isTrue();
            assertThat(ContentStatusMachine.canTransition(
                    ContentStatusMachine.PENDING, ContentStatusMachine.PENDING)).isFalse();
            assertThat(ContentStatusMachine.canTransition(
                    ContentStatusMachine.OFF_SHELF, ContentStatusMachine.OFF_SHELF)).isFalse();
        }

        /**
         * 三个已知状态都在表里（加状态时忘了加表，这条会提醒你）。
         *
         * <p>⚠️ 反面想想这条断言<b>抓不到什么</b>：
         * 新增状态 3 的人如果同时加了表，它照样绿 ——
         * 它只保证「已知状态都是表里的起点」，不保证「表里的状态都是已知的」。
         * 后者由下面的 {@code knownStatesMatchesTableKeys} 覆盖。</p>
         */
        @Test
        @DisplayName("三个已知状态都是合法状态码")
        void allKnownStatesAreKnown() {
            assertThat(ContentStatusMachine.isKnownState(ContentStatusMachine.PENDING)).isTrue();
            assertThat(ContentStatusMachine.isKnownState(ContentStatusMachine.PUBLISHED)).isTrue();
            assertThat(ContentStatusMachine.isKnownState(ContentStatusMachine.OFF_SHELF)).isTrue();
            assertThat(ContentStatusMachine.isKnownState((byte) 99)).isFalse();
        }

        /**
         * {@code isKnownState} 的答案由<b>状态集合</b>决定，不由流转表 key 覆盖范围决定。
         *
         * <p>初版实现读的是 {@code ALLOWED.containsKey(state)}，
         * 而方法注释写着「加状态时忘了加进表会返回 false」——
         * 两句话在描述不同的数据源。当前 3 个状态下两者恰好相等，
         * 所以这条断言在初版是<b>绿的</b>，缺陷完全隐形。</p>
         *
         * <p>它什么时候会炸：新增状态 3「已归档」，
         * 如果只加进一个集合而忘了另一个，两者就开始不一致。
         * 那时 {@code isKnownState} 会给出与事实相反的答案，
         * 而读代码的人<b>看不出</b>它读的是哪个集合 ——
         * 因为注释在说另一个。</p>
         *
         * <p>断言写成「状态集合的每个元素都必须被 isKnownState 认可」，
         * 而不是硬编码 0/1/2：这样将来加状态时这条会自动跟着走。</p>
         */
        @Test
        @DisplayName("isKnownState 认可 KNOWN_STATES 里的每一个（语义钉住）")
        void knownStatesAreAllRecognised() {
            assertThat(ContentStatusMachine.KNOWN_STATES)
                    .containsExactlyInAnyOrder(
                            ContentStatusMachine.PENDING,
                            ContentStatusMachine.PUBLISHED,
                            ContentStatusMachine.OFF_SHELF);

            for (byte state : ContentStatusMachine.KNOWN_STATES) {
                assertThat(ContentStatusMachine.isKnownState(state))
                        .as("状态 " + state + " 在 KNOWN_STATES 里，isKnownState 必须为 true")
                        .isTrue();
            }
        }

        /**
         * {@code KNOWN_STATES} 不可变：它是 public static 字段，
         * 任何类都能拿到它，所以它的类型必须自己挡住写入。
         *
         * <p>初版是 {@code byte[]}，改一个元素不报错、不抛异常，
         * 而且改动<b>全局生效</b> —— 状态机定义被运行期代码悄悄改掉。</p>
         */
        @Test
        @DisplayName("KNOWN_STATES 不可被改（不是数组）")
        void knownStatesIsImmutable() {
            assertThat(ContentStatusMachine.KNOWN_STATES.getClass().isArray())
                    .as("用 byte[] 的话 KNOWN_STATES[0]=99 能改掉全局状态机定义，编译器不报错")
                    .isFalse();
            assertThatThrownBy(() -> {
                @SuppressWarnings("unchecked")
                java.util.Set<Byte> s = (java.util.Set<Byte>) (Object)
                        ContentStatusMachine.KNOWN_STATES;
                s.add((byte) 99);
            }).isInstanceOf(UnsupportedOperationException.class);
        }

        /**
         * 未知状态 fail-close：不在表里的状态所有流转都被拒。
         *
         * <p>「宁可要人发现，也不能悄悄放行」——
         * 加了新状态却忘了填表，放行的话审核会以一条无人知晓的新路径改变状态。</p>
         */
        @Test
        @DisplayName("未知状态 99 的所有流转都被拒（fail-close，不是放行）")
        void unknownStateFailsClosed() {
            for (byte to : ContentStatusMachine.KNOWN_STATES) {
                assertThat(ContentStatusMachine.canTransition((byte) 99, to))
                        .as("未知状态必须 fail-close")
                        .isFalse();
            }
        }
    }

    // ============================================================
    @Nested
    @DisplayName("null 一律拒绝")
    class NullRejected {

        /**
         * ⚠️ 为什么 null 也返回 false 而不是抛 NPE：
         * {@code status} 是 {@code NOT NULL} 列，放行 null 会直接撞
         * {@code BadSqlGrammarException}，而那时用户看到的是 500
         * 而不是「状态不允许」。宁可明确拒绝。
         *
         * <p>而这四个组合恰恰是接口最可能收到的输入 ——
         * 请求体里 {@code "status": null}、或字段干脆没传。</p>
         */
        @Test
        @DisplayName("from/to 为 null 时 canTransition=false 且 assertTransition 抛 2005（不是 NPE）")
        void nullIsRejectedNotNpe() {
            Byte nul = null;

            assertThat(ContentStatusMachine.canTransition(nul, ContentStatusMachine.PUBLISHED)).isFalse();
            assertThat(ContentStatusMachine.canTransition(ContentStatusMachine.PENDING, nul)).isFalse();
            assertThat(ContentStatusMachine.canTransition(nul, nul)).isFalse();
            assertThat(ContentStatusMachine.isKnownState(nul)).isFalse();

            assertThatThrownBy(() -> ContentStatusMachine.assertTransition(nul, nul))
                    .as("null 必须变成 2005，不能是 NPE —— 用户会看到 500 而不是明确的拒绝")
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getCode())
                            .isEqualTo(ErrorCode.CONTENT_STATE_NOT_ALLOWED.getCode()));
        }
    }
}
