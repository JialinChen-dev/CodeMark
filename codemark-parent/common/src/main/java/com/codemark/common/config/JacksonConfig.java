package com.codemark.common.config;

import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateTimeDeserializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateTimeSerializer;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 全局 JSON 序列化规范：实现 frontend/docs/api.md 0.7 节的两条铁律
 * （Long → String、LocalDateTime → ISO-8601），前后端契约以该文档为准。
 * 两条规则的完整 why 见 {@link #jsonCustomizer()} 方法内注释。
 *
 * @author codemark
 */
@Configuration
public class JacksonConfig {

    /** 契约规定的统一时间格式，见 api.md 0.7-3 */
    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer jsonCustomizer() {
        return builder -> {
            /*
             * 规则 1：Long → String（关键，不配会产生难查的 bug）。
             * 主键用雪花算法生成，是 19 位数字，而 JavaScript 的 Number 只能安全表示
             * 2^53-1（16 位），超出的部分会被静默截断。症状很有迷惑性：
             * 列表接口能正常显示（数值被截断但字段还在），但拿这个 ID 去请求详情时
             * 查不到数据 —— 因为前端发出去的 ID 已经和数据库里的不是同一个数了。
             * 把 Long 统一序列化成字符串即可根治，前端对应的类型声明必须写 string。
             */
            // Long / long 一律序列化为字符串，避免前端精度丢失
            builder.serializerByType(Long.class, ToStringSerializer.instance);
            builder.serializerByType(Long.TYPE, ToStringSerializer.instance);

            /*
             * 规则 2：LocalDateTime → ISO-8601 字符串。Spring Boot 默认输出 ISO 格式
             * （2026-09-10T14:30:00），但显式声明更安全：一旦有人加了
             * spring.jackson.serialization.write-dates-as-timestamps=true，
             * 时间会变成 [2026,9,10,14,30] 这样的数组，前端所有时间显示会同时崩掉，
             * 且报错信息完全不指向根因。这里把它固定下来。
             */
            // 时间统一为 ISO-8601 字符串
            builder.serializerByType(LocalDateTime.class,
                    new LocalDateTimeSerializer(DATE_TIME_FORMATTER));
            builder.deserializerByType(LocalDateTime.class,
                    new LocalDateTimeDeserializer(DATE_TIME_FORMATTER));
        };
    }
}
