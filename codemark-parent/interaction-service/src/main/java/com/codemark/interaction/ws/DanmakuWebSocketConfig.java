package com.codemark.interaction.ws;

import com.codemark.common.auth.PublicPaths;
import com.codemark.common.utils.JwtUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * 弹幕 WebSocket 配置。
 */
@Configuration
@EnableWebSocketMessageBroker
public class DanmakuWebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final JwtUtils jwtUtils;
    private final DanmakuSessionRegistry sessionRegistry;
    private final long sendIntervalMs;
    private final long receiveTimeoutMs;

    public DanmakuWebSocketConfig(JwtUtils jwtUtils,
            DanmakuSessionRegistry sessionRegistry,
            @Value("${codemark.danmaku.heartbeat.send-interval-ms:30000}") long sendIntervalMs,
            @Value("${codemark.danmaku.heartbeat.receive-timeout-ms:60000}") long receiveTimeoutMs) {
        this.jwtUtils = jwtUtils;
        this.sessionRegistry = sessionRegistry;
        this.sendIntervalMs = sendIntervalMs;
        this.receiveTimeoutMs = receiveTimeoutMs;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        // withSockJS() 才让 /ws/danmaku 之外还能服务 xhr-streaming / xhr-polling 客户端。
        // ⚠️ 代价：降级传输带不了自定义 header，所以 HandshakeInterceptor 必须也从 query 读 token。
        // 端点路径取自 PublicPaths（漂移点 P4）：网关路由与匿名白名单用的是同一个值，
        // 在这里再写一遍字面量就会出现「网关放行 /ws/danmaku、服务监听 /ws/danmaku2」这种静默 404。
        registry.addEndpoint(PublicPaths.DANMAKU_WS_PATH)
                .setAllowedOriginPatterns("*")
                .addInterceptors(new DanmakuHandshakeInterceptor(jwtUtils))
                .withSockJS();
    }

    /**
     * 为什么 in-memory broker 就够，暂不引外部 broker：
     * 单实例阶段 {@code enableSimpleBroker} 完全够用。引Redis / RabbitMQ relay 是为了
     * 多实例时把订阅关系广播出去—— 那时实例才能无状态化水平扩容。
     * <b>本项目当前单实例</b>，提前引入只会多一个依赖和一类故障（broker 连不上），
     * 却换不到任何东西。等真需要多实例时再改，这里的代码不用动。
     *
     * <p>
     * ⚠️ 但要记住 Day19 教学页里那条：引broker relay 才是「用 WebSocket」的真正理由。
     * 只为了多实例丢消息而引 relay 是本末倒置。
     * </p>
     */
    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        // 心跳：两个值都是必需的，少配一个的后果不同 ——
        // send-interval 是服务端多久发一次 ping，receive-timeout 是多久收不到任何帧就判定断连。
        // ⚠️ 不配心跳的真正代价不是「断线晚发现」，而是<b>半开连接</b>：
        // 对端已经断了但服务端不知道，连接表一直涨，久了就是内存泄漏 + 僵尸连接。
        // 两个值要留 2 倍余量（60s timeout 配 30s send），因为一次往返可能碰上网络抖动。
        //
        // ⚠️ 调度器必须<b>显式传</b>给 broker。踩过的两条弯路：
        // ① 只丢一个 TaskScheduler bean 进去 → broker 启动抛
        // IllegalArgumentException: Heartbeat values configured but no TaskScheduler
        // provided
        // （broker 不做按类型自动注入，它只认显式传入的）。
        // ② 注册名为 messageBrokerTaskScheduler 的 bean → BeanDefinitionOverrideException，
        // 那个名字是框架内部按名注入用的，且报错完全不提「名字冲突」这件事。
        // 显式传是唯一不依赖框架内部约定的做法。
        config.enableSimpleBroker("/topic")
                .setHeartbeatValue(new long[] { sendIntervalMs, receiveTimeoutMs })
                .setTaskScheduler(heartbeatScheduler());
        config.setApplicationDestinationPrefixes("/app");
        config.setUserDestinationPrefix("/user");
    }

    /**
     * 心跳专用调度器。
     *
     * <p>
     * 双线程而非默认单线程：单线程被其它任务（SockJS 的超时清理等）占住会拖住心跳，
     * 表现是「偶发断连」—— 比完全不发心跳更难查。
     * </p>
     */
    private ThreadPoolTaskScheduler heartbeatScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("danmaku-heartbeat-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(5);
        // 必须手动 initialize：它不经 Spring 容器生命周期，容器不会替我们调 initialize()
        scheduler.initialize();
        return scheduler;
    }

    /**
     * 把「连接关闭时清理映射」接到真实回调上。
     *
     * <p>
     * ⚠️ 这一步<b>不能省</b>：{@code DanmakuSessionRegistry.unregister()} 是普通方法，
     * Spring 不会自动调它。少注册这个 factory 的症状是
     * 「功能全对、测试全绿、跑几天后内存一路涨」——
     * 因为半开连接与僵尸连接都不会报任何错。
     * </p>
     */
    @Bean
    public WebSocketHandlerDecoratorFactory danmakuSessionCleanup(DanmakuSessionRegistry sessionRegistry) {
        return DanmakuSessionRegistry.cleanupOnClose(sessionRegistry);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        // 拦截器挂在这里（消息入站）而不是握手期：连接登记要在 CONNECT 帧到达时做，
        // 而握手期还没拿到 STOMP 命令。两者的时机不同，职责也不同，不能合并。
        registration.interceptors(sessionRegistry);
    }
}