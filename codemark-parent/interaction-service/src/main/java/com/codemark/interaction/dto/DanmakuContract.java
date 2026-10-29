package com.codemark.interaction.dto;

/**
 * 契约 3.7 弹幕字段约束的单一来源（漂移点 P11）。
 *
 * <p>此前这三个值是分散的：{@code @Size(max=64)} 在 DTO、{@code MAX_TEXT_LENGTH=64} 在
 * {@code DanmakuServiceImpl}、Day32 消费端又抄了一份 —— 改一处就能让 HTTP 入口放行、
 * 消费端拒绝（或者反过来），而两边都不会报错。</p>
 *
 * <p>放在 {@code dto} 包而不是 {@code config}/{@code common}：它是契约的一部分，
 * 与 {@link DanmakuMode} 同层；不放进 {@code common} 是因为这个约束只属于弹幕，
 * 跨服务共享反而会让别的服务误用一份与它无关的产品规则。</p>
 *
 * <p>⚠️ 前端 {@code frontend/src/composables/useDanmakuPlayback.ts} 与
 * {@code docs/api.md} 3.7 仍有各自的一份文案级副本 —— 跨语言无法共享常量，
 * 改这里时那两处要手工同步（这是 P11 收敛后仍然剩下的部分）。</p>
 */
public final class DanmakuContract {

    /** 文本长度上下界（字符数）。{@code @Size(max=...)} 的注解值必须是编译期常量，故写成常量 */
    public static final int MIN_TEXT_LENGTH = 1;
    public static final int MAX_TEXT_LENGTH = 64;

    /** 颜色缺省值：契约 3.7 中 {@code color} 可选，不传就用它 */
    public static final String DEFAULT_COLOR = "#FFFFFF";

    private DanmakuContract() {
    }
}
