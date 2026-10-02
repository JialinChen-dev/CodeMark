package com.codemark.content.controller;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.result.Result;
import com.codemark.common.utils.UserContextHolder;
import com.codemark.content.dto.ChunkInitRequest;
import com.codemark.content.dto.ChunkMergeRequest;
import com.codemark.content.service.ChunkUploadService;
import com.codemark.content.vo.ChunkInitVO;
import com.codemark.content.vo.ChunkUploadVO;
import com.codemark.content.vo.UploadVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * 2.9.2 分片上传三步（契约见 {@code frontend/docs/api.md} 2.9.2）。
 *
 * <p><b>类级不挂 {@code @RequestMapping} 短前缀</b>，方法写全路径：网关按
 * {@code Path=/api/content/**} 路由过来，服务内映射必须与契约一字不差。
 * 挂了短前缀的表现是「网关路由到了、服务内 404」，且没有任何报错指向这里。</p>
 *
 * <p><b>@RequestParam 名字必须显式写</b>：省略名字要靠 {@code -parameters}
 * 编译开关，而开关状态不是这段代码能控制的（本项目特意补过这个开关，
 * 但显式名字不依赖任何构建配置）。</p>
 *
 * <p>三个端点都不在白名单里，是刻意的：上传要写磁盘、占空间，
 * 匿名放行等于把磁盘开放给所有人。</p>
 */
@RestController
@Tag(name = "分片上传")
public class ChunkUploadController {

    private final ChunkUploadService chunkUploadService;

    public ChunkUploadController(ChunkUploadService chunkUploadService) {
        this.chunkUploadService = chunkUploadService;
    }

    @PostMapping("/api/content/upload/chunk/init")
    @Operation(summary = "初始化分片上传任务", description = "返回 uploadId；后续两步都带它")
    public Result<ChunkInitVO> init(@RequestBody ChunkInitRequest request) {
        return Result.success(chunkUploadService.init(requireUserId(), request));
    }

    @PostMapping("/api/content/upload/chunk")
    @Operation(summary = "上传单个分片", description = "同一 (uploadId, chunkIndex) 重复或并发上传均幂等")
    public Result<ChunkUploadVO> chunk(@RequestParam(name = "uploadId") String uploadId,
                                       @RequestParam(name = "chunkIndex") int chunkIndex,
                                       @RequestParam(name = "file") MultipartFile file) throws IOException {
        return Result.success(chunkUploadService.uploadChunk(requireUserId(), uploadId, chunkIndex, file));
    }

    @PostMapping("/api/content/upload/chunk/merge")
    @Operation(summary = "合并分片", description = "重复调用返回首次结果，不重新生成文件")
    public Result<UploadVO> merge(@RequestBody ChunkMergeRequest request) throws IOException {
        return Result.success(chunkUploadService.merge(requireUserId(), request.uploadId()));
    }

    /**
     * 拦截器已经保证非白名单路径一定有身份；这里是最后一道闸门 ——
     * 万一将来有人把上传加进白名单，缺了它会变成 NPE（500），而不是 401。
     */
    private Long requireUserId() {
        Long userId = UserContextHolder.getUserId();
        if (userId == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return userId;
    }
}
