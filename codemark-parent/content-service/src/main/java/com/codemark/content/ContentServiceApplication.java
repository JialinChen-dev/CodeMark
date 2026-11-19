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
        // Day35 压测调优：Feign 未引入 feign-hc5 时走 JDK HttpURLConnection，
        // 其 keep-alive 连接池每目标主机默认只保留 5 条（http.maxConnections）。
        // 装配详情要同步调 user-service / interaction-service，500+ QPS 下 5 条连接
        // 被借空，新请求只能新建 TCP → TIME_WAIT 洪水 → 耗尽 Windows 16384 个
        // 临时端口，实测表现为 JMeter 端 java.net.BindException、作者装配静默降级。
        // 必须在任何 HttpURLConnection 建立前设置（keep-alive 缓存初始化时读取一次），
        // 所以放在 main 最前面，而不是等第一次 Feign 调用才生效。
        // 已由运维 -Dhttp.maxConnections=N 指定时尊重它，不覆盖
        if (System.getProperty("http.maxConnections") == null) {
            System.setProperty("http.maxConnections", "300");
        }
        SpringApplication.run(ContentServiceApplication.class, args);
    }
}
