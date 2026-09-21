package com.codemark.content.support;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;

/**
 * 让 MyBatis-Plus 能在「不启动 Spring 容器」的单元测试里工作。
 *
 * <h3>为什么需要这个</h3>
 * MP 的 {@code lambdaQuery()} / {@code removeById()} 依赖两类元数据：
 * 实体对应的 {@code TableInfo}，以及 {@code Tag::getTagName} 这类方法引用所需的 lambda 缓存。
 * 正常运行时它们由 MP 在容器启动阶段扫描 mapper 建立；纯 Mockito 单元测试没有这个过程，
 * 于是报 {@code "can not find lambda cache for this entity"} 或 {@code tableInfo is null}。
 *
 * <p>这里手动触发一次初始化，等价于 MP 启动时做的事。代价是两行代码，
 * 换来的是 Service 层业务逻辑可以被快速单元测试，不必起容器、连数据库。</p>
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
