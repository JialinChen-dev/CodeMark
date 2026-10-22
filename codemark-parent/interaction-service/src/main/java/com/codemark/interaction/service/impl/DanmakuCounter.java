package com.codemark.interaction.service.impl;

/**
 * 弹幕限流用的「窗口计数」端口：把「原子自增 + 窗口过期」从具体中间件里隔离出来。
 * 实现必须让自增与 TTL 在一次服务端执行里完成，否则会留下永不过期的 key。
 */
public interface DanmakuCounter {

    /**
     * 原子自增并保证窗口 TTL，返回自增后的窗口内计数。
     * 调用方每次判定只调一次 —— 不做「先查后增」（那是 TOCTOU，Day21 同源坑）。
     */
    long incrementAndGet(String key, long windowMillis);

    /** 当前窗口内计数；key 不存在或已过期返回 0 */
    long get(String key);

    /**
     * 计数后端不可用（连不上、命令异常、超时）。
     * 实现必须把客户端异常包装成它 —— 上层据此降级，且不向上泄漏中间件类型。
     */
    class UnavailableException extends RuntimeException {

        public UnavailableException(String message, Throwable cause) {
            super(message, cause);
        }

        public UnavailableException(String message) {
            super(message);
        }
    }
}
