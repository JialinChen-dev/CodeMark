package com.codemark.common.exception;

import com.codemark.common.result.Result;
import lombok.extern.slf4j.Slf4j;

import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理
 */
@Slf4j
@RestControllerAdvice   //处理Controller异常
public class GlobalExceptionHandler {
    //业务异常处理
    @ExceptionHandler(BusinessException.class)
    public  Result<?> handleBusinessException(BusinessException e){
        log.warn("业务异常：{}",e.getMessage());
        return Result.fail(e.getCode(),e.getMessage());
    }
    //系统异常处理
    @ExceptionHandler(Exception.class)
    public  Result<?> handleSystemException(Exception e){
        log.error("系统异常：{}",e.getMessage(),e);
        return Result.fail(500,"系统异常");
    }
    //参数校验异常处理
    @ExceptionHandler (MethodArgumentNotValidException.class)
    public  Result<?> handleMethodArgumentNotValidException(MethodArgumentNotValidException e){
        log.warn("参数校验异常：{}",e.getMessage());
        return Result.fail(400,"参数校验异常");
    }
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public Result<?> handleMissingServletRequestParameterException(MissingServletRequestParameterException e){
        log.warn("缺少必要参数",e.getParameterName());
        return Result.fail(400,"缺少必要参数");
    }

}