package com.codemark.content;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Day26 A2：移除 Redis exclude —— 详情缓存需要自动配置提供连接工厂。
 * Day29 T1：启用定时任务，浏览量每 10s 批量落库。
 */
@SpringBootApplication
@ComponentScan(basePackages = { "com.codemark.common", "com.codemark.content" })
@EnableDiscoveryClient
@EnableFeignClients(basePackages = "com.codemark.common.feign")
@EnableScheduling
public class ContentServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(ContentServiceApplication.class, args);
    }
}
