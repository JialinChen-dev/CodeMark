package com.codemark.user.config;

import com.codemark.common.utils.JwtUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 注册 JWT 工具类。
 *
 * <p>密钥与有效期都从配置读，不写死在代码里；网关用的是同一份配置，
 * 两边不一致的表现是「登录成功但所有接口 401」，且报错不指向根因。</p>
 */
@Configuration
public class JwtConfig {

    @Bean
    public JwtUtils jwtUtils(@Value("${jwt.secret}") String secret,
                             @Value("${jwt.expire}") long expire) {
        return new JwtUtils(secret, expire);
    }
}
