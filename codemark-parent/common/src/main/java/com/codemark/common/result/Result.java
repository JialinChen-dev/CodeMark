package com.codemark.common.result;

import lombok.Getter;

import java.io.Serializable;

@Getter
public class Result<T> implements Serializable {

    /** 成功码。判断成功一律走 isSuccess()，不要在调用点手写 200 ——
     *  AGENT.md 禁止魔法数字，而「code == 200」这个判断在服务间调用点会重复出现多次。 */
    public static final int SUCCESS_CODE = 200;

    private Integer code;
    private String msg;
    private T data;
    //私有构造
    private Result(){}
    //静态工厂
    public static <T> Result<T> success() {
        Result<T> result = new Result<>();
        result.code = SUCCESS_CODE;
        result.msg = "success";
        return result;
    }

    public static <T> Result<T> success(T data) {
        Result<T> result = new Result<>();
        result.code = SUCCESS_CODE;
        result.msg = "success";
        result.data = data;
        return result;
    }
    public static <T> Result<T> fail(Integer code,String msg){
        Result<T> result = new Result<>();
        result.code = code;
        result.msg = msg;
        return result;
    }

    /**
     * 按 {@link com.codemark.common.exception.ErrorCode} 构造失败结果。
     *
     * <p>给「Feign 调用方」用：服务间调用拿到的是 {@code Result} 而不是异常，
     * 要把 code 还原成 {@code BusinessException} 就得先知道它对应哪个枚举。
     * 直接传枚举而不是 (code, msg) 两张皮，避免文案在两处各抄一遍。</p>
     */
    public static <T> Result<T> fail(com.codemark.common.exception.ErrorCode errorCode){
        return fail(errorCode.getCode(), errorCode.getMessage());
    }
    /**
     * 是否成功。服务间调用的调用点一律问这个，不直接比 code ——
     * 比 code 就要写 200，而 200 是魔法数字。
     */
    public boolean isSuccess() {
        return code != null && code == SUCCESS_CODE;
    }

    public static <T> Result<T> error(String msg){
        Result<T> result = new Result<>();
        result.code = 500;
        result.msg = msg;
        return result;
    }
}
