package com.codemark.interaction.config;

import com.codemark.common.utils.JwtUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 注册 JWT 工具类。
 *
 * <p>JwtUtils 不是 {@code @Component}，由各服务显式注册 —— 因为网关（WebFlux）
 * 与业务服务共用同一个类，但网关不扫 common 包。各服务各注册一份是为了让
 * 「本服务用的是哪份密钥配置」在代码里看得见：两边配置不一致的表现是
 * 「登录成功但所有接口 401」，且报错完全不指向根因。</p>
 */
@Configuration
public class JwtConfig {

    @Bean
    public JwtUtils jwtUtils(@Value("${jwt.secret}") String secret,
                             @Value("${jwt.expire}") long expire) {
        return new JwtUtils(secret, expire);
    }
}