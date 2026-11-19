package com.codemark.interaction;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.ComponentScan;

// Day28：去掉 RedisAutoConfiguration / RedisReactiveAutoConfiguration / RedisRepositoriesAutoConfiguration
// 三个 exclude —— 弹幕限流要走 Redis 共享计数（DanmakuRateLimiter 的注释里已预告）。
// 当初排除的理由是"服务里没有任何 Redis 客户端依赖"，这个前提今天不再成立。
@SpringBootApplication
// 与 content-service 同理：默认扫描范围不含 com.codemark.common，
// 会把 JacksonConfig（Long→String / ISO 时间）、MyMetaObjectHandler（自动填充时间）、
// GlobalExceptionHandler（统一异常）全部漏掉。多个 @ComponentScan 时自己的包不能漏写。
@ComponentScan(basePackages = {"com.codemark.common", "com.codemark.interaction"})
@EnableDiscoveryClient
// basePackages 必须显式给：Feign 接口在 common 模块的 com.codemark.common.feign 包下，
// 而本启动类在 com.codemark.interaction —— 默认只扫启动类所在包，会扫不到，
// 于是 ContentFeignClient 没有代理实现，点赞接口调用时抛 "No Feign Client for loadBalancing defined"。
// ⚠️ 这个坑测试抓不到：@MockBean 直接注册 mock、不经过 Feign 扫描，
//    于是「单测全绿但服务起不来」。与另两个服务保持同一写法。
@EnableFeignClients(basePackages = "com.codemark.common.feign")
public class InteractionServiceApplication {

    public static void main(String[] args) {
        // Day35 压测调优：与 content-service 同理。本服务点赞时经 Feign 调 content-service，
        // JDK HttpURLConnection 的 keep-alive 池每主机默认 5 条连接，高并发下同样会
        // 连接 churn 耗尽临时端口。放在 main 最前面，保证在 keep-alive 缓存初始化前生效。
        // 已由运维 -Dhttp.maxConnections=N 指定时尊重它，不覆盖
        if (System.getProperty("http.maxConnections") == null) {
            System.setProperty("http.maxConnections", "300");
        }
        SpringApplication.run(InteractionServiceApplication.class, args);
    }

}
