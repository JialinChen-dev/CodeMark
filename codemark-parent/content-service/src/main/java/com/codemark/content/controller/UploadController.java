package com.codemark.content.controller;

import com.codemark.common.result.Result;
import com.codemark.content.service.UploadService;
import com.codemark.content.vo.UploadVO;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * 2.9.1 单片上传，契约见 {@code frontend/docs/api.md} 2.9.1。
 *
 * <p>类级不挂 {@code @RequestMapping} 短前缀，方法写全路径：网关按
 * {@code Path=/api/content/**} 路由过来，服务内映射必须与契约一字不差。</p>
 *
 * <h3>这个端点不在白名单里，是刻意的</h3>
 * <p>{@code PublicPaths} 只放行 {@code GET /api/content/contents} 这类只读接口，
 * POST 一律要求登录 —— 上传是写磁盘、占空间的操作，匿名放行等于把磁盘开放给所有人。
 * 所以这里不读 {@code X-User-Id} 也不代表匿名可用：请求根本到不了这里。</p>
 *
 * <p>参数名显式写死：省略名字要靠 {@code -parameters} 编译开关，
 * 而开关状态不是这段代码能控制的，显式名字不依赖任何构建配置。</p>
 */
@RestController
public class UploadController {

    private final UploadService uploadService;

    public UploadController(UploadService uploadService) {
        this.uploadService = uploadService;
    }

    @PostMapping("/api/content/upload")
    public Result<UploadVO> upload(@RequestParam(name = "file") MultipartFile file,
                                   @RequestParam(name = "type") String type) throws IOException {
        return Result.success(uploadService.upload(file, type));
    }
}
