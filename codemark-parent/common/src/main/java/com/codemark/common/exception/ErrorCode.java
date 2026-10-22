package com.codemark.common.exception;

import org.springframework.http.HttpStatus;

import java.util.Arrays;

/**
 * 业务错误码的单一事实源：code + 默认文案 + HTTP 状态码 三位一体
 * （契约依据 {@code frontend/docs/api.md} 第 0.5 节错误码表，逐条对应）。
 * 此前"2003 是什么"这个知识散布在三处（抛出点的文案、CodeToHttpStatus 的映射注释、
 * Controller 的 Swagger 描述），漏一处就静默漂移；收敛后新增错误 = 加一行枚举，其余全部自动推导。
 * 三类 code 的口径见 {@link #statusOf(int)}。
 */
public enum ErrorCode {

    // ---------- 通用 ----------
    UNAUTHORIZED(401, "未登录", HttpStatus.UNAUTHORIZED),
    PARAM_INVALID(400, "参数不合法", HttpStatus.BAD_REQUEST),

    // ---------- 1xxx 用户域 ----------
    USER_NOT_FOUND(1001, "用户不存在", HttpStatus.NOT_FOUND),
    USERNAME_DUPLICATED(1002, "用户名已存在", HttpStatus.CONFLICT),
    LOGIN_FAILED(1003, "用户名或密码错误", HttpStatus.UNAUTHORIZED),
    ACCOUNT_DISABLED(1004, "账号已被禁用", HttpStatus.FORBIDDEN),
    TOKEN_EXPIRED(1005, "token 已过期", HttpStatus.UNAUTHORIZED),
    TOKEN_INVALID(1006, "token 无效", HttpStatus.UNAUTHORIZED),
    REFRESH_TOKEN_INVALID(1007, "刷新令牌无效或过期", HttpStatus.UNAUTHORIZED),
    PHONE_DUPLICATED(1008, "手机号已注册", HttpStatus.CONFLICT),

    // ---------- 2xxx 内容域 ----------
    CONTENT_NOT_FOUND(2001, "内容不存在", HttpStatus.NOT_FOUND),
    CONTENT_FORBIDDEN(2002, "内容不可见", HttpStatus.FORBIDDEN),
    TAG_DUPLICATE(2003, "标签已存在", HttpStatus.CONFLICT),
    TAG_HAS_CONTENT(2004, "标签下仍有内容，不可删除", HttpStatus.CONFLICT),
    CONTENT_STATE_NOT_ALLOWED(2005, "内容状态不允许该操作", HttpStatus.BAD_REQUEST),
    FILE_TYPE_UNSUPPORTED(2006, "文件类型不支持", HttpStatus.BAD_REQUEST),
    FILE_TOO_LARGE(2007, "文件超出大小限制", HttpStatus.BAD_REQUEST),
    TAG_NOT_FOUND(2008, "标签不存在", HttpStatus.NOT_FOUND),
    // 2.9.2 分片上传。2009 用 404 而非 403：跨用户访问别人的 uploadId 时，
    // 返回 403 等于告诉对方「这个 uploadId 确实存在」，是信息泄露。
    UPLOAD_TASK_NOT_FOUND(2009, "上传任务不存在或已过期", HttpStatus.NOT_FOUND),
    CHUNK_INCOMPLETE(2010, "分片不完整", HttpStatus.BAD_REQUEST),
    UPLOAD_STATE_NOT_ALLOWED(2011, "上传任务状态不允许该操作", HttpStatus.CONFLICT),

    // ---------- 3xxx 互动域 ----------
    LIKE_DUPLICATED(3001, "重复点赞", HttpStatus.CONFLICT),
    LIKE_NOT_FOUND(3002, "未点赞，无法取消", HttpStatus.NOT_FOUND),
    COMMENT_TOO_FREQUENT(3003, "评论过于频繁", HttpStatus.TOO_MANY_REQUESTS),
    COMMENT_DEPTH_EXCEEDED(3004, "评论层级超出限制", HttpStatus.BAD_REQUEST),
    DANMAKU_TOO_LONG(3005, "弹幕内容长度超出限制", HttpStatus.BAD_REQUEST),
    DANMAKU_TOO_FREQUENT(3006, "弹幕发送过于频繁", HttpStatus.TOO_MANY_REQUESTS),
    NOTIFICATION_NOT_FOUND(3007, "通知不存在", HttpStatus.NOT_FOUND),
    REPLY_TARGET_NOT_FOUND(3008, "要回复的评论不存在或已被删除", HttpStatus.NOT_FOUND),
    CANNOT_REPLY_SELF(3009, "不能回复自己的评论", HttpStatus.BAD_REQUEST),
    // 3010 = 限流后端（Redis）不可用时的降级态拒绝。它和 3006 必须分开：
    // 3006 是"你发太快"，3010 是"我们现在发不出去"，用户下一步动作不同。
    DANMAKU_RATE_LIMIT_DEGRADED(3010, "弹幕暂时发不出去，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE),

    // ---------- 4xxx 后台管理域（Day24） ----------
    //
    // ⚠️ 刻意用 4xxx 而不是「复用通用码 400/403」：
    // 通用码里 PARAM_INVALID(400) 的文案是「参数不合法」，
    // 而「两个管理员在同一条内容上同时点审核」不是参数问题，是并发冲突 ——
    // 用 400 的话前端只能弹「参数不合法，请检查」，管理员会一直重试，
    // 而正确引导是「刷新后重试」。
    // 另一侧「不能禁用自己」用 403 也不对：403 的文案是「没有权限」，
    // 而管理员本人是有权限的，只是这个操作不被允许。
    //
    // 换句话说：<b>这四个码的可观察行为都与原通用码不同，
    // 所以不能合并</b>。业务码与 HTTP 码同名（403/400）是最容易埋的坑，
    // 前端拿到 4003 时如果按 HTTP 码去查表会查不到文案。
    CONCURRENT_MODIFICATION(4001, "内容状态已被他人修改，请刷新后重试", HttpStatus.CONFLICT),
    VALIDATION_ERROR(4002, "参数校验失败", HttpStatus.BAD_REQUEST),
    FORBIDDEN(4003, "该操作不被允许", HttpStatus.FORBIDDEN),

    // ---------- 9xxx 网关 ----------
    GATEWAY_RATE_LIMITED(9001, "网关限流", HttpStatus.TOO_MANY_REQUESTS),
    DOWNSTREAM_UNAVAILABLE(9002, "下游服务不可用", HttpStatus.SERVICE_UNAVAILABLE);

    private final int code;
    private final String message;
    private final HttpStatus httpStatus;

    ErrorCode(int code, String message, HttpStatus httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }

    public int getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    /** 按 code 查枚举，没有对应项返回 null */
    public static ErrorCode of(int code) {
        return Arrays.stream(values())
                .filter(e -> e.code == code)
                .findFirst()
                .orElse(null);
    }

    /**
     * code → HTTP 状态码。三类 code：通用码（&lt; 1000）code 即 HTTP 语义（400/401/403...），
     * 枚举里只收实际被抛出的 401；细分码（&gt;= 1000）查本枚举的映射；
     * 未收录的 code 走本方法兜底（先按「code 本身是 HTTP 语义」解析，再回退 500）。
     * 宁可暴露 500，也不返回「HTTP 200 但业务失败」的反模式。
     */
    public static HttpStatus statusOf(int code) {
        ErrorCode matched = of(code);
        if (matched != null) {
            return matched.httpStatus;
        }
        try {
            return HttpStatus.valueOf(code);
        } catch (IllegalArgumentException e) {
            return HttpStatus.INTERNAL_SERVER_ERROR;
        }
    }
}
