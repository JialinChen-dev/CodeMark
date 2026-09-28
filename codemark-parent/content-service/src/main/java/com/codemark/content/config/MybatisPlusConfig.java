package com.codemark.content.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 插件配置。
 *
 * <p>Day13 之前全仓没有任何分页拦截器 —— IPage 参数传了也没人改写 SQL，
 * 查询会<b>静默返回全表</b>（不报错，数据量大才炸），这是「配置没生效」型
 * 事故的经典款。注册 {@link PaginationInnerInterceptor} 后：业务 SQL 里
 * 永远不写 LIMIT，由拦截器改写出「COUNT + LIMIT」两条 SQL。</p>
 */
@Configuration
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}
