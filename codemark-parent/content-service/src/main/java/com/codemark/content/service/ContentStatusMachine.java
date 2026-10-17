package com.codemark.content.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;

import java.util.Map;
import java.util.Set;

/**
 * 内容状态机（Day24 L1）：用一张「from → 允许的 to」流转表断言内容状态是否允许变更。
 */
public final class ContentStatusMachine {

    /** 待审核 */
    public static final byte PENDING = 0;
    /** 已发布 */
    public static final byte PUBLISHED = 1;
    /** 已下架 */
    public static final byte OFF_SHELF = 2;

    /**
     * 全部已知状态。
     *
     * <p>
     * ⚠️ 刻意写成 {@code Set} 而不是数组：数组是<b>可变</b>的，
     * 任何拿到它的类都能 {@code KNOWN_STATES[0] = 99} 改掉全局状态机定义，
     * 而且编译器不报错。
     * </p>
     *
     * <p>
     * 它与 {@link #ALLOWED} 的关系是<b>有意的冗余</b>：
     * {@code ALLOWED} 的 key 只包含「作为起点出现过」的状态，
     * 两者在当前 3 个状态下恰好相等，但语义不同 ——
     * 将来加一个「只能作为终态、不能作为起点」的状态时，
     * {@code ALLOWED} 里不会有它，而它仍然是合法状态。
     * 把两者绑成一个数据源，就再也表达不了这种状态了。
     * </p>
     */
    public static final Set<Byte> KNOWN_STATES = Set.of(PENDING, PUBLISHED, OFF_SHELF);

    /**
     * 允许的流转表：key 是「从哪」，value 是「可以到哪」。表驱动，不是 if 链。
     *
     * <pre>
     *   0 待审  → {1, 2}    审核通过 / 驳回下架
     *   1 已发布 → {1, 2}    重复通过(幂等) / 下架
     *   2 已下架 → {1}       仅允许「误判纠正」回通过
     * </pre>
     *
     * <p>
     * <b>为什么不用 {@code if (from == A && to == B)}</b>：加一个状态要改 <b>N 处</b>，
     * 漏一处就出现一条隐蔽的非法路径；if 链看不出全貌，得通读方法体；
     * if 链必须造对象才能测，而这张表是<b>纯函数</b>，
     * 能用 {@code @ParameterizedTest} 穷举 3×3 全 9 种组合。
     * </p>
     *
     * <p>
     * 只有「已发布」允许流转到自身：契约 4.2 第 5 条，审核必须幂等，
     * 管理员对已发布内容再点一次「通过」应当成功（误判要能纠正），所以 {@code 1 → 1} 在表里。
     * 而 {@code 0 → 0} 与 {@code 2 → 2} <b>不在</b>表里：它们没有对应的用户操作，
     * 放行只会让「谁都没动、状态却被改写成一样」这种脏数据通过审计。
     * </p>
     *
     * <p>
     * 用 {@link Map#of} 而不是可变 Map：这张表不该在运行期被改，
     * 不可变从类型上就杜绝了「某个 Service 偷偷往里加一条」的写法。
     * </p>
     */
    private static final Map<Byte, Set<Byte>> ALLOWED = Map.of(
            PENDING, Set.of(PUBLISHED, OFF_SHELF),
            // 已发布 → 已发布是幂等重复通过；→ 下架是正常下架
            PUBLISHED, Set.of(PUBLISHED, OFF_SHELF),
            // 已下架 → 只允许回通过（误判纠正）。**不允许改回待审**
            // —— 那会让审计记录失去意义（契约 4.2 第 4 条）
            OFF_SHELF, Set.of(PUBLISHED));

    private ContentStatusMachine() {
    }

    /**
     * 断言流转合法，非法则抛 {@link ErrorCode#CONTENT_STATE_NOT_ALLOWED}（2005）。
     *
     * <p>
     * 抛错而不是静默忽略：静默忽略会让管理员以为「审核成功了」，
     * 而内容状态其实没变 —— 界面上看不出差别，审核工作就这么丢了。
     * </p>
     *
     * @param from 当前状态
     * @param to   目标状态
     * @throws BusinessException code 2005
     */
    public static void assertTransition(Byte from, Byte to) {
        if (!canTransition(from, to)) {
            throw new BusinessException(ErrorCode.CONTENT_STATE_NOT_ALLOWED,
                    "内容状态不允许从 " + from + " 变更为 " + to);
        }
    }

    /**
     * 是否允许流转。纯函数，无副作用，可穷举测试。
     *
     * <p>⚠️ {@code from} 或 {@code to} 为 null 一律返回 false：
     * status 是 {@code NOT NULL} 列，放行 null 会直接撞 BadSqlGrammarException，
     * 而那时用户看到的是 500 而不是「状态不允许」。宁可明确拒绝。</p>
     *
     * <p><b>不在表里的状态 = fail-close</b>：{@code ALLOWED.get(from)} 返回 null 时直接拒绝。
     * 加了新状态却忘了填表，它的所有流转都会被拒 —— 宁可要人发现，也不能悄悄放行。</p>
     */
    public static boolean canTransition(Byte from, Byte to) {
        if (from == null || to == null) {
            return false;
        }
        Set<Byte> allowed = ALLOWED.get(from);
        // allowed == null 表示 from 是个未知状态 → fail-close
        return allowed != null && allowed.contains(to);
    }

    /**
     * 该状态是否是一个<b>合法状态码</b>。
     *
     * <p>
     * ⚠️ 这里读的是 {@link #KNOWN_STATES}，<b>不是</b> {@code ALLOWED.containsKey} ——
     * 初版写的是后者，注释却写着「加状态时忘了加进表会返回 false」，
     * 于是出现了一个更隐蔽的问题：<b>状态与流转表脱钩</b>。
     * 假设新增状态 3「已归档」，只加进 {@code KNOWN_STATES} 而忘了加进
     * {@code ALLOWED}，那么 {@code isKnownState(3)} 竟然返回 false，
     * 读代码的人会以为「这个状态不存在」，而它其实已经加进状态集合了。
     * 注释与代码不一致时，注释会开始骗人。
     * </p>
     *
     * <p>
     * 读 {@code KNOWN_STATES} 才是对的：这个方法的语义是
     * 「这个状态码合法吗」，而合法性由状态集合定义，不由流转表定义。
     * </p>
     */
    public static boolean isKnownState(Byte state) {
        return state != null && KNOWN_STATES.contains(state);
    }
}
