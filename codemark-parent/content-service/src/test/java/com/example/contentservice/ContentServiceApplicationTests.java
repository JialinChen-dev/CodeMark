package com.example.contentservice;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 脚手架残留：包名 com.example.contentservice 与启动类 com.codemark.content 不同包，
 * 直接 @SpringBootTest 会报 "Unable to find a @SpringBootConfiguration"。
 *
 * 本模块还没有 test 环境的配置（H2 / 关闭 Nacos），强行启用会在 CI 上红。
 * 等 Day13 给内容服务补测试配置后再打开，并改为显式指定 classes。
 */
@Disabled("脚手架残留，等待补 test 环境配置后启用")
@SpringBootTest
class ContentServiceApplicationTests {

    @Test
    void contextLoads() {
    }

}
