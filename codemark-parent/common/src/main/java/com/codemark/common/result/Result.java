package com.codemark.common.result;

import lombok.Getter;

import java.io.Serializable;

@Getter
public class Result<T> implements Serializable {
    private Integer code;
    private String msg;
    private T data;
    //私有构造
    private Result(){}
    //静态工厂
    public static <T> Result<T> success() {
        Result<T> result = new Result<>();
        result.code = 200;
        result.msg = "success";
        return result;
    }

    public static <T> Result<T> success(T data) {
        Result<T> result = new Result<>();
        result.code = 200;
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
    public static <T> Result<T> error(String msg){
        Result<T> result = new Result<>();
        result.code = 500;
        result.msg = msg;
        return result;
    }
}
