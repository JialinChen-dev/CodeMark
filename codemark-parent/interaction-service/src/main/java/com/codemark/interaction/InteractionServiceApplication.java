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
@EnableFeignClients
public class InteractionServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(InteractionServiceApplication.class, args);
    }

}
