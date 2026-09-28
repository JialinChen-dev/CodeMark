package com.codemark.content.support;

import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;

import java.sql.Connection;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 红灯③的计数器：统计一次请求真正 prepare 了多少条 SQL。
 *
 * <p>挂 StatementHandler.prepare —— 每条真实执行的 SQL 都会经过一次 prepare，
 * 包括分页插件自动生成的 COUNT。这是「N+1 防回潮」的机械化证据：
 * 不靠肉眼数代码，靠运行时计数断言（列表请求 SQL ≤ 3 + Feign 恰好 1 次）。</p>
 *
 * <p>仅测试作用域：以 {@code Interceptor} bean 形式注册，mybatis-plus 的
 * 自动装配会把它和 PaginationInnerInterceptor 一起挂到 SqlSessionFactory 上。</p>
 */
@Intercepts(@Signature(type = StatementHandler.class, method = "prepare",
        args = {Connection.class, Integer.class}))
public class SqlCountInterceptor implements Interceptor {

    private final AtomicLong count = new AtomicLong();

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        count.incrementAndGet();
        return invocation.proceed();
    }

    public long current() {
        return count.get();
    }

    public void reset() {
        count.set(0);
    }
}
