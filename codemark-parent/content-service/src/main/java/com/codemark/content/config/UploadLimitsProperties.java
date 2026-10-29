package com.codemark.content.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

/**
 * 上传上限的单一配置来源（漂移点 P6）。
 *
 * <p>收敛前这些数字散在五处：{@link com.codemark.content.dto.UploadType} 的枚举常量
 * （5MB / 5MB / 2GB）、{@code ChunkUploadServiceImpl} 的三个常量（2GB / 10MB / 2000）、
 * 前端 {@code upload-limits.ts}、{@code .env} 里三个从未被引用的键、{@code docs/api.md} 2.9。
 * 改一处就有一类请求在前端放行、在后端被拒（或反过来），而两边都不会报错。</p>
 *
 * <p>收敛后：后端只读这里，值来自 .env 的 {@code UPLOAD_*}；前端与 api.md 是跨语言副本，
 * 改这里要手工同步（.env.example 与 api.md 已互相注明）。</p>
 *
 * <p>⚠️ <b>刻意不设 Java 默认值</b>：给了默认值就等于「yml 少写一个键也不报错」，
 * 于是改 .env 与改代码都能生效，又回到漂移。缺配置时由 {@link #requireConfigured()} 启动即失败。</p>
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "codemark.upload.limits")
public class UploadLimitsProperties {

    /** 单片上限（cover / avatar），单位 MB。契约 2.9.1 */
    private long singleMaxMb;

    /** video 的分片合并后总量上限，单位 MB。契约 2.9.2（与「单片上限」不是一回事） */
    private long videoMaxMb;

    /** 单片分片大小上限，单位 MB。契约 2.9.2 */
    private long chunkMaxMb;

    /** 分片总数上限。保护性上限，不是业务规则 */
    private int maxChunks;

    /**
     * 缺配置即启动失败。
     *
     * <p>用 {@code IllegalStateException} 而不是 @Validated：content-service 没有显式引入
     * validation starter，靠注解约束会「配了但不生效」——那比没有更糟。</p>
     */
    @PostConstruct
    void requireConfigured() {
        if (singleMaxMb <= 0 || videoMaxMb <= 0 || chunkMaxMb <= 0 || maxChunks <= 0) {
            throw new IllegalStateException(
                    "codemark.upload.limits 配置缺失或非法（single-max-mb=" + singleMaxMb
                            + ", video-max-mb=" + videoMaxMb + ", chunk-max-mb=" + chunkMaxMb
                            + ", max-chunks=" + maxChunks + "）—— 检查 .env 的 UPLOAD_* 与 yml");
        }
        if (chunkMaxMb > videoMaxMb) {
            throw new IllegalStateException(
                    "单片分片上限(" + chunkMaxMb + "MB) 大于视频总量上限(" + videoMaxMb + "MB)："
                            + "一个分片就超过整体上限，合并分支永远走不到");
        }
    }

    public long singleMaxBytes() {
        return singleMaxMb * 1024L * 1024L;
    }

    public long videoMaxBytes() {
        return videoMaxMb * 1024L * 1024L;
    }

    public long chunkMaxBytes() {
        return chunkMaxMb * 1024L * 1024L;
    }
}
