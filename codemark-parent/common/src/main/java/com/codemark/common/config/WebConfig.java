package com.codemark.common.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Value("${codemark.web.interceptor.enabled:true}")
    private boolean interceptorEnabled;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        if (interceptorEnabled) {
            // /internal/** 是给网关（或内部服务）查角色用的，调用方不会有用户上下文，
            // 不能让它走「必须带 X-User-Id」的拦截器，否则网关二次校验永远 401。
            registry.addInterceptor(new UserContextInterceptor())
                    .addPathPatterns("/**")
                    .excludePathPatterns("/api/user/login", "/api/user/register", "/api/user/check", "/internal/**");
        }
    }
}
