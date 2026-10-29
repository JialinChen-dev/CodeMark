package com.codemark.interaction.kafka;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T4 红灯：中间件客户端的用法必须收口成唯一入口，且调用方拿不到 Future。
 * 只检查接口形状，不调用发送逻辑，避免测试依赖 broker。
 */
@SpringBootTest
class KafkaProducerContractRedTest {

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("T4/B5：只允许一个 publish(topic,key,payload) 发送入口，返回 void")
    void singleVoidPublishEntryPoint() {
        List<Method> publishers = Arrays.stream(context.getBeanDefinitionNames())
                .map(context::getType)
                .filter(type -> type != null && type.getName().startsWith("com.codemark.interaction"))
                .distinct()
                .flatMap(type -> Arrays.stream(type.getMethods()))
                .filter(method -> method.getName().equals("publish"))
                .filter(method -> method.getParameterCount() == 3)
                .filter(method -> method.getParameterTypes()[0] == String.class)
                .filter(method -> method.getParameterTypes()[1] == String.class)
                .filter(method -> method.getParameterTypes()[2] == Object.class)
                .toList();

        assertThat(publishers)
                .as("只允许一个发送入口：KafkaTemplate 不得散落在各 Service")
                .hasSize(1);
        assertThat(publishers.get(0).getReturnType())
                .as("发送入口必须返回 void，否则迟早有人 .get() 把异步变回同步")
                .isEqualTo(void.class);
    }
}
