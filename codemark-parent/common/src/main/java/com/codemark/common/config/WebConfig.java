package com.codemark.common.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web MVC 配置：注册用户上下文拦截器。
 *
 * <p>放行路径不在这里配 —— 拦截器内部自己问 {@link PublicPaths}（单一事实源）。
 * 之前「BUILTIN_EXCLUDES 硬编码 + 各服务 yml 的 extra-exclude-paths」的三处漂移
 * 就是本类造成的，那条配置链路已随 {@link PublicPaths} 的引入整体删除。</p>
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Value("${codemark.web.interceptor.enabled:true}")
    private boolean interceptorEnabled;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        if (interceptorEnabled) {
            registry.addInterceptor(new UserContextInterceptor())
                    .addPathPatterns("/**");
        }
    }
}
