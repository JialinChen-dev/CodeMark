package com.codemark.interaction;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisReactiveAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.ComponentScan;

@SpringBootApplication(exclude = {
        RedisAutoConfiguration.class,
        RedisReactiveAutoConfiguration.class,
        RedisRepositoriesAutoConfiguration.class,
})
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
        SpringApplication.run(InteractionServiceApplication.class, args);
    }

}
