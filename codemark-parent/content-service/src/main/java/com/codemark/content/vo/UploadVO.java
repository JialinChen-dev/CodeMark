package com.codemark.content.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 上传结果，契约见 {@code frontend/docs/api.md} 2.9.1（与 2.9.2 合并结果共用这一个结构）。
 *
 * <p>{@code size} 用 long 而不是 int：字节数在别处（视频 2 GB）会溢出 int，
 * 5 MB 的图片今天不会，但换了个 type 就埋雷的地方不值得省这几个字符。</p>
 */
@Data
@Schema(name = "UploadVO", description = "上传结果")
public class UploadVO {

    /** 相对路径，如 /media/cover/2026/09/uuid.jpg —— 不含域名，方便换 CDN 不改库 */
    @Schema(description = "文件访问路径（相对）")
    private String url;

    /** 服务端生成的文件名，前端拿它回显；不含原始文件名的任何字符 */
    @Schema(description = "重命名后的文件名")
    private String fileName;

    /** 实际落盘字节数，不是客户端声明的大小 */
    @Schema(description = "文件字节数")
    private long size;

    public static UploadVO of(String url, String fileName, long size) {
        UploadVO vo = new UploadVO();
        vo.setUrl(url);
        vo.setFileName(fileName);
        vo.setSize(size);
        return vo;
    }
}
