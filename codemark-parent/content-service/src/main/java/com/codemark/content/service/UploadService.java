package com.codemark.content.service;

import com.codemark.content.vo.UploadVO;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * 文件上传，契约见 {@code frontend/docs/api.md} 2.9.1（单片）。
 *
 * <p>只做一件事：把一个 multipart 文件，在四道校验之后落到存储根目录，返回可访问路径。
 * 不做秒传、不做分片、不做压缩、不做异步 —— 那些是二期的事，混进来只会让
 * 「一个 5 MB 的图片是怎么落盘的」这件事变得讲不清楚。</p>
 */
public interface UploadService {

    /**
     * @param file 上传的文件，不能为空
     * @param type {@code cover} / {@code avatar}；{@code video} 返回 400（走分片端点）
     * @throws com.codemark.common.exception.BusinessException
     *         2006 类型不支持 / 2007 超大小 / 400 参数层
     * @throws IOException 落盘失败（磁盘满、权限不足）—— 由全局处理器兜底成 500
     */
    UploadVO upload(MultipartFile file, String type) throws IOException;
}
