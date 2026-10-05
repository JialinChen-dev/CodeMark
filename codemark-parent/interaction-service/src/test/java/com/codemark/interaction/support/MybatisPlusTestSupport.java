package com.codemark.interaction.support;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;

/**
 * 让 MyBatis-Plus 能在「不启动 Spring 容器」的单元测试里工作。
 *
 * <p>与 content-service / user-service 的同名类同一份实现（各自模块一份，
 * 因为 test-jar 不共享、而复制一份比建 test-jar 便宜）。
 * 原因：MP 的 {@code lambdaQuery()} 依赖实体对应的 {@code TableInfo} 元数据，
 * 正常运行时由 MP 在容器启动阶段扫描 mapper 建立；纯 Mockito 测试没有这个过程，
 * 于是报 {@code "can not find lambda cache for this entity"}。</p>
 */
public final class MybatisPlusTestSupport {

    private MybatisPlusTestSupport() {
    }

    public static void initTableInfo(Class<?>... entityClasses) {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        for (Class<?> clazz : entityClasses) {
            TableInfoHelper.initTableInfo(assistant, clazz);
        }
    }
}