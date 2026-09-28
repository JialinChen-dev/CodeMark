package com.codemark.user;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.stereotype.Component;

@SpringBootApplication
@EnableDiscoveryClient
// basePackages 必须显式给：Feign 接口在 common 模块的 com.codemark.common.feign 包下，
// 而本启动类在 com.codemark.user —— 默认只扫启动类所在包，会扫不到。
// ⚠️ 这个坑测试抓不到：@MockBean 直接注册 mock、不经过 Feign 扫描，
// 于是「单测全绿但服务起不来」。与 ContentServiceApplication 保持同一写法。
@EnableFeignClients(basePackages = "com.codemark.common.feign")
@ComponentScan(basePackages = {"com.codemark.common","com.codemark.user"})
public class UserServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(UserServiceApplication.class, args);
    }

}
