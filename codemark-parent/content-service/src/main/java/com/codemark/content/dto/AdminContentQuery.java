package com.codemark.content.dto;

import com.codemark.content.service.ContentStatusMachine;

/**
 * 后台审核列表的筛选参数（契约 4.1）。
 *
 * <p>⚠️ 这里刻意<b>不直接用契约语义去查库</b>：
 * 契约 4.1 的 {@code status} 就是库里语义（0 待审 / 1 已发布 / 2 已下架），
 * 两者方向一致，所以不需要翻译。但<b>「不传」要翻译成「待审」</b> ——
 * 审核队列天然只关心待办。</p>
 *
 * <p>对比用户列表（4.3）：那里不传 = <b>不筛选</b>，默认全部。
 * 两个接口对「不传」的处理刻意不同，
 * 因为管理员打开「审核队列」时想看的是待办，打开「用户管理」时想看的是全部。
 * 把它们统一成一种语义，管理员每次都要多点一下「筛选」才能看到该看的东西。</p>
 *
 * @param keyword  标题模糊匹配；null / 空白 = 不筛选
 * @param dbStatus 库里语义的 status；<b>null = 待审核</b>（不是不筛选！）
 */
public record AdminContentQuery(String keyword, Byte dbStatus) {

    /** 审核队列默认只看待审核 */
    public static final Byte DEFAULT_STATUS = ContentStatusMachine.PENDING;

    /**
     * 归一化。
     *
     * <p>非法值一律<b>当未传</b>而不是报错：后台是内部页面，
     * 一个手滑的 {@code status=abc} 不该弹 400 让管理员以为系统坏了。
     * 而「当未传」= 待审核，正是这个页面最该看到的默认视图。</p>
     *
     * <p>⚠️ {@code "all"} 是契约里的显式值（{@code status=int 或 all}），
     * 所以归一化<b>只能接受 String</b>：
     * Controller 用 {@code Byte} 接会在参数绑定阶段就抛 400，
     * 根本到不了这里。接参类型必须跟着契约的联合类型走。</p>
     */
    public static AdminContentQuery of(String keyword, String status) {
        return new AdminContentQuery(
                (keyword == null || keyword.isBlank()) ? null : keyword.trim(),
                normalizeStatus(status));
    }

    /**
     * 契约 status → 库里 status。
     *
     * <p>只有三种结果：待审 / 指定状态 / 全部（all）。</p>
     */
    private static Byte normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return DEFAULT_STATUS;              // 不传 = 只看待审核
        }
        String v = status.trim();
        if ("all".equalsIgnoreCase(v)) {
            return null;                          // all = 不筛选
        }
        Byte parsed = tryParse(v);
        // 未知值当未传（= 待审核）而不是「查不到任何东西」：
        // 审核员不会去填 2 以外的非法值，真填了也不该看到「队列是空的」
        // 这种像坏了的界面。
        return parsed != null ? parsed : DEFAULT_STATUS;
    }

    /**
     * 只接受 0 / 1 / 2 —— 与 {@link ContentStatusMachine#isKnownState} 同义。
     *
     * <p>⚠️ {@code Byte.parseByte} 对非数字会抛 {@code NumberFormatException}，
     * 对超范围值会抛 {@code NumberFormatException} 而不是越界异常，
     * 所以 catch 住数字异常就够了。这里<b>不用 tryParse 的通用逻辑</b>，
     * 因为「abc」和「5」虽然都被拒绝，但理由不同：
     * 前者是格式错，后者是「这个状态不存在」。</p>
     */
    private static Byte tryParse(String v) {
        try {
            byte b = Byte.parseByte(v);
            return ContentStatusMachine.isKnownState(b) ? b : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
