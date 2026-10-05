package com.codemark.interaction.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 弹幕模式（契约 3.7：{@code mode} 1 滚动 2 顶部 3 底部）。
 *
 * <p>为什么给三个值建枚举而不用常量：{@code mode} 只在两处出现 ——
 * Service 的校验与默认值。<code>if (mode != 1 && mode != 2 && mode != 3)</code>
 * 这种写法有两个问题：数字的含义只存在于这句话里，
 * 以及新增模式时要记得回来改这个 if（而编译器不会提醒）。
 * 枚举让「合法值有哪些」变成一份可枚举、可测试的清单。</p>
 */
@Schema(name = "DanmakuMode", description = "弹幕模式")
public enum DanmakuMode {

    /** 横向滚动（默认） */
    SCROLL((byte) 1, "滚动"),
    /** 顶部固定 */
    TOP((byte) 2, "顶部"),
    /** 底部固定 */
    BOTTOM((byte) 3, "底部");

    private final byte code;
    private final String label;

    DanmakuMode(byte code, String label) {
        this.code = code;
        this.label = label;
    }

    public byte getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    /** 契约默认模式：不传时用它 */
    public static DanmakuMode defaultMode() {
        return SCROLL;
    }

    /**
     * 是否为合法模式值。
     *
     * <p>用于<b>拒绝</b>非法值而不是静默兜底：静默改成滚动会让前端的 bug
     * 永远发现不了（用户以为设了顶部模式，实际全在滚）。</p>
     */
    public static boolean isValid(Byte code) {
        if (code == null) {
            return true;
        }
        for (DanmakuMode mode : values()) {
            if (mode.code == code) {
                return true;
            }
        }
        return false;
    }
}