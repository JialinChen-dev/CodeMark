package com.codemark.content.service;

import com.codemark.content.dto.ChunkInitRequest;
import com.codemark.content.vo.ChunkInitVO;
import com.codemark.content.vo.ChunkUploadVO;
import com.codemark.content.vo.UploadVO;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * 分片上传（api.md 2.9.2）三步：初始化 → 并发传片 → 合并。
 *
 * <h3>userId 为什么显式传参而不是在 Service 里读 ThreadLocal</h3>
 * <p>读 {@code UserContextHolder} 的方法没法在单测里验证「跨用户会被拒」——
 * 要么起容器，要么往 ThreadLocal 里塞值。显式传参之后，越权规则变成一个
 * 普通的参数断言，一条单测就能钉住。</p>
 */
public interface ChunkUploadService {

    /**
     * 初始化上传任务。
     *
     * @param userId 当前登录用户（Controller 从 UserContextHolder 翻译而来）
     * @param req    请求白名单
     */
    ChunkInitVO init(Long userId, ChunkInitRequest req);

    /**
     * 上传单个分片。同一 {@code (uploadId, chunkIndex)} 重复或并发上传一律成功，
     * 由数据库唯一索引裁决，不产生重复记录也不损坏已落盘的分片。
     */
    ChunkUploadVO uploadChunk(Long userId, String uploadId, int chunkIndex, MultipartFile file) throws IOException;

    /** 合并。已合并过的 uploadId 再次调用返回首次结果，不重新生成文件。 */
    UploadVO merge(Long userId, String uploadId) throws IOException;
}
