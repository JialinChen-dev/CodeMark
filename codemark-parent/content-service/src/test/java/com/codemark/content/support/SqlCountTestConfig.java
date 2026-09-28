package com.codemark.content.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * SQL 计数器的<b>共享</b>测试配置：所有要断言「SQL 条数」的测试都 {@code @Import} 这一份。
 *
 * <h3>为什么必须抽出来</h3>
 * bean 名来自工厂方法名（{@code sqlCountInterceptor}），与写在哪个类里无关。
 * 所以如果两个测试类各自声明一个 {@code @TestConfiguration} 内部类来提供它，
 * Spring 会看到两个<b>同名</b> bean 定义，抛
 * {@code BeanDefinitionOverrideException} —— 后加载的那个测试类连容器都起不来，
 * 而报错信息指不到真正的原因（看起来像配置坏了，实际是重名）。
 *
 * <p>抽成一份后，新增测试只需 {@code @Import(SqlCountTestConfig.class)}，
 * 不会再因为「照着现有测试复制一个」而踩同一个坑。</p>
 */
@TestConfiguration
public class SqlCountTestConfig {

    @Bean
    SqlCountInterceptor sqlCountInterceptor() {
        return new SqlCountInterceptor();
    }
}
