package com.codemark.content.util;

/**
 * 文件魔数（文件头字节）嗅探：只信字节，不信扩展名。
 *
 * <h3>HEAD_LEN 为什么是 12</h3>
 * <p>JPEG 的特征在第 0~2 字节，PNG 在第 0~7 字节，但 WEBP 的第二段标记
 * {@code "WEBP"} 落在第 8~11 字节。只读 8 字节会把 WEBP 判成「RIFF 容器」——
 * 而 AVI 也是 RIFF 开头，等于放行了一个非图片文件。</p>
 *
 * <p>不识别返回 null，由调用方决定错误码 —— 这个工具只回答「是什么」，不回答「要不要」。</p>
 */
public final class FileMagic {

    /** 能覆盖 WEBP 第二段标记的最短长度，别改小 */
    public static final int HEAD_LEN = 12;

    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] RIFF = {'R', 'I', 'F', 'F'};
    private static final byte[] WEBP = {'W', 'E', 'B', 'P'};
    private static final int RIFF_TYPE_OFFSET = 8;

    private FileMagic() {
    }

    /**
     * @param head 至少 {@link #HEAD_LEN} 字节的文件头
     * @return 归一化扩展名（{@code jpg} / {@code png} / {@code webp}）；无法识别或长度不足返回 null
     */
    public static String sniff(byte[] head) {
        if (head.length < HEAD_LEN) {
            return null;
        }
        if (matches(head, JPEG, 0)) {
            return "jpg";
        }
        if (matches(head, PNG, 0)) {
            return "png";
        }
        if (matches(head, RIFF, 0) && matches(head, WEBP, RIFF_TYPE_OFFSET)) {
            return "webp";
        }
        return null;
    }

    private static boolean matches(byte[] head, byte[] magic, int offset) {
        for (int i = 0; i < magic.length; i++) {
            if (head[offset + i] != magic[i]) {
                return false;
            }
        }
        return true;
    }
}
