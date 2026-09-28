package com.codemark.common.exception;

import lombok.Getter;

/**
 * 业务异常：必须携带 {@link ErrorCode}。
 *
 * <p>code 和文案都来自枚举，调用方不再手写魔法数字 ——
 * 之前 {@code new BusinessException(2003, "标签已存在")} 的写法让
 * 「数字是什么意思」「文案是什么」在每个抛出点各抄一遍，三处知识必然漂移。</p>
 */
@Getter
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;

    public BusinessException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    /**
     * 带具体文案的构造器：code / HTTP 状态仍由枚举决定，只有提示语被替换。
     *
     * <p>用于同一 code 下前端需要区分具体原因的场景（如 400 下的
     * 「视频地址不能为空」「视频时长不能为空」）——笼统一句「参数不合法」
     * 会让用户不知道该改哪个输入框，这与 {@code @Valid} 失败时返回字段级
     * 文案的原则一致。</p>
     */
    public BusinessException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public int getCode() {
        return errorCode.getCode();
    }
}
