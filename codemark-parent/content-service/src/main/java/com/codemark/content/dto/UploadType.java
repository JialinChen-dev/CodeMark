package com.codemark.content.dto;

import lombok.Getter;

import java.util.Set;

/**
 * 上传类型：{@code type} 参数的有限枚举，契约见 {@code frontend/docs/api.md} 2.9。
 * 必须是枚举而不是 String：{@code type} 会参与存储路径与返回 URL 的拼接（{@code /media/{type}/...}），
 * 让任意字符串流进路径拼接等于把「往哪个目录写文件」交给客户端；收敛成枚举后，能进路径的只有这里写死的三个词。
 */
@Getter
public enum UploadType {

    COVER("cover", 5L * 1024 * 1024, false, Set.of("jpg", "png", "webp")),
    AVATAR("avatar", 5L * 1024 * 1024, false, Set.of("jpg", "png", "webp")),
    /** 只走 2.9.2 分片端点；这里的 maxBytes 是分片合并后的整体上限（2 GB，契约 2.9.2） */
    VIDEO("video", 2L * 1024 * 1024 * 1024, true, Set.of("mp4"));

    private final String value;
    private final long maxBytes;
    /**
     * true = 该类型不允许单片上传，只能走分片端点。
     *
     * <p>
     * 为什么 VIDEO 在枚举里，却不被单片端点接受：契约要求 {@code type=video}
     * 返回 <b>400</b> 而不是 2006 —— video 是系统里合法的类型，只是<b>这个单片端点
     * 不接受它</b>（要走 2.9.2 分片端点，Day16）；而 {@code type=attachment} 这种
     * 系统里根本不存在的类型才是 2006。想分清这两种情况，枚举就必须认识 video，
     * {@code chunkOnly} 就是这条分界线。
     * </p>
     */
    private final boolean chunkOnly;
    /**
     * 「魔数嗅探的结论白名单」，不是「客户端传来的文件名后缀白名单」。
     * 契约写的 {@code .jpg .jpeg} 是两种后缀、同一种格式，嗅探统一输出 {@code jpg}。
     */
    private final Set<String> allowedExts;

    UploadType(String value, long maxBytes, boolean chunkOnly, Set<String> allowedExts) {
        this.value = value;
        this.maxBytes = maxBytes;
        this.chunkOnly = chunkOnly;
        this.allowedExts = allowedExts;
    }

    /** 嗅探出的扩展名是否在本类型允许范围内 */
    public boolean allows(String ext) {
        return allowedExts.contains(ext);
    }

    /**
     * 原始参数 → 枚举。无法识别返回 null，由调用方决定是 2006 还是 400。
     *
     * <p>
     * 这里做 trim 但不做大小写转换：契约里 {@code type} 是前端按枚举写死的下拉值，
     * 宽松匹配只会让「前端传了 Cover 也能过」变成事实标准，之后没人敢收紧。
     * </p>
     */
    public static UploadType of(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        for (UploadType type : values()) {
            if (type.value.equals(trimmed)) {
                return type;
            }
        }
        return null;
    }
}
