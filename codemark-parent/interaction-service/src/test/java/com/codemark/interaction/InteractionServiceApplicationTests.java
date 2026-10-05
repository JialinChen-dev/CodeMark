package com.codemark.interaction;

import com.codemark.common.feign.ContentFeignClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 全上下文加载 —— 本模块唯一能抓「装配期」问题的测试。
 *
 * <p>为什么它比别的测试更重要：Feign 客户端扫描、拦截器注册、WebSocket broker 配置
 * 这些都发生在容器启动阶段。而 {@code @MockBean} 会直接注册 mock、
 * <b>绕过 Feign 扫描与 FactoryBean 创建</b>，于是「所有单测全绿但服务起不来」
 * 在这套测试里是常态，不是意外。任何新增 Feign 客户端 / bean 装配改动，
 * 跑完自己的测试后必须再跑一次它。</p>
 *
 * <p>{@code @MockBean} 这里仍然需要：真正的 Feign 代理要连 Nacos 拿服务列表，
 * 测试环境没起 Nacos。替换掉的是「网络」，保留的是「这个 bean 存在且被装配」。</p>
 */
@SpringBootTest
class InteractionServiceApplicationTests {

    @MockBean
    private ContentFeignClient contentFeignClient;

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("容器能起来，且 Feign 客户端已被注册为 bean")
    void contextLoads() {
        assertThat(context.getBean(ContentFeignClient.class)).isNotNull();
    }
}