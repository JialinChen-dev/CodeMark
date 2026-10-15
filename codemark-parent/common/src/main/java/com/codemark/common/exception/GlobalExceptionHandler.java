package com.codemark.common.exception;

import com.codemark.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.stream.Collectors;

/**
 * 全局异常处理。
 *
 * <p>契约依据 {@code frontend/docs/api.md} 第 0.3 节：HTTP 状态码承担协议语义，
 * 必须与 code 一致。因此每个 handler 都返回 {@link ResponseEntity} 显式设置状态码，
 * 而不是直接 return 一个 {@code Result}（那样一律是 HTTP 200，正是文档里点名反对的反模式）。</p>
 *
 * <p>code → HTTP 状态码的换算集中在 {@link ErrorCode#statusOf(int)}，这里不做重复的 switch。</p>
 */
@Slf4j
@RestControllerAdvice   // 处理 Controller 异常
public class GlobalExceptionHandler {

    /**
     * 业务异常：HTTP 状态码由 code 换算而来，见 {@link ErrorCode}。
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<?>> handleBusinessException(BusinessException e) {
        int code = e.getCode();
        HttpStatus status = ErrorCode.statusOf(code);
        // 只有 5xx 才打 error：4xx 是调用方的问题，不是系统故障，不该污染错误告警
        if (status.is5xxServerError()) {
            log.error("业务异常[系统级]：code={}, msg={}", code, e.getMessage(), e);
        } else {
            log.warn("业务异常：code={}, msg={}", code, e.getMessage());
        }
        return ResponseEntity.status(status).body(Result.fail(code, e.getMessage()));
    }

    /**
     * 上传体积超过容器的 multipart 上限（{@code spring.servlet.multipart.max-file-size}）。
     *
     * <p>契约 api.md 2.9.1 规定超大小返回 {@code 2007}。不认领这个异常，超限请求会掉进
     * 兜底 handler 变成 500 —— 于是「用户选了张 30 MB 的图」和「磁盘满了」在监控里
     * 长得一模一样，而前者是调用方的正常输入，根本不该报警。</p>
     *
     * <p>业务侧还有一层按 type 分级的校验（cover/avatar 5 MB），那是正常路径；
     * 这条只是防洪闸，兜住「大到连 Controller 都没进去」的那部分。</p>
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<?>> handleMaxUploadSizeExceededException(MaxUploadSizeExceededException e) {
        log.warn("上传文件超出容器上限：{}", e.getMessage());
        return ResponseEntity.status(ErrorCode.FILE_TOO_LARGE.getHttpStatus())
                .body(Result.fail(ErrorCode.FILE_TOO_LARGE.getCode(), ErrorCode.FILE_TOO_LARGE.getMessage()));
    }

    /**
     * 系统异常：统一 500，且**不把异常信息透给前端**（可能含 SQL、堆栈、内网地址）。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<?>> handleSystemException(Exception e) {
        log.error("系统异常：{}", e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Result.fail(500, "系统异常"));
    }

    /**
     * {@code @Valid} 校验 {@code @RequestBody} 失败。
     *
     * <p>返回**具体哪个字段错了**，而不是笼统一句"参数校验异常"——
     * 前端据此把错误挂在对应输入框下面；笼统文案会让用户不知道该改哪个框。</p>
     */
    /**
     * {@code @Valid} 校验失败 → <b>400</b>。
     *
     * <p>⚠️ 这里一度被改成 4002（理由是「前端只登记了 4xxx」），<b>已回退</b>：
     * 契约 0.5 的错误码表把「参数校验失败」明确登记为 {@code 400}，
     * 并注明触发场景是「{@code @Valid} 不通过、必填缺失、长度越界」——
     * 与本方法一字对应。改它等于让实现偏离契约。</p>
     *
     * <p><b>那前端查不到文案怎么办？</b>答案是去前端补一条 400 的文案，
     * 而不是改后端的码 —— 后端码是契约的一部分，改它影响所有接口；
     * 前端文案表是本项目内部的事，缺一条文案影响面小得多。</p>
     *
     * <p>这也解释了为什么「审核没填理由」返回 4002 是<b>对的</b>：
     * 那条校验写在 Service 里、依据的是契约 4.2 的业务规则（trim 后非空），
     * 而不是 {@code @Valid} 的字段级约束。两条路径、两类语义、不同码。</p>
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<?>> handleMethodArgumentNotValidException(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(this::describe)
                .collect(Collectors.joining("; "));
        log.warn("参数校验异常：{}", msg);
        return ResponseEntity.badRequest().body(Result.fail(400, msg));
    }

    /**
     * 参数类型转换失败：路径变量 / 请求参数的类型对不上（{@code /users/abc}、
     * 超出 Long 范围的 id 都走这里）。
     *
     * <p>契约依据 api.md 0.3：<b>参数层错误一律 400，不新造业务码</b>。
     * 之前没人认领这个异常，它掉进兜底的 {@code Exception} handler 变成 500，
     * 于是「用户手滑输错」和「服务真炸了」在监控里长得一样 ——
     * 4xx 是调用方的问题，5xx 才是我们的故障，混在一起等于让告警系统失去意义。
     * （联调 1.6 时发现，加这条之前 {@code GET /api/user/users/abc} 返回 500。）</p>
     *
     * <p>回显参数名是安全的（接口签名本来就是公开的）；但不回显原始值，
     * 免得把用户输入原样反射到日志/响应里。</p>
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result<?>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        String msg = "参数类型错误：" + e.getName();
        if (e.getRequiredType() != null) {
            msg = msg + "（应为 " + e.getRequiredType().getSimpleName() + "）";
        }
        log.warn("{}，收到无法转换的值", msg);
        return ResponseEntity.badRequest().body(Result.fail(400, msg));
    }

    /**
     * 请求体不是合法 JSON（或字段类型对不上）。同属参数层错误 → 400。
     *
     * <p>只回笼统文案：<b>不把解析异常信息透出去</b>，它可能含内部类名、字段结构，
     * 属于没必要暴露的实现细节。排查靠服务端日志。</p>
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<?>> handleNotReadable(HttpMessageNotReadableException e) {
        log.warn("请求体解析失败：{}", e.getMessage());
        return ResponseEntity.badRequest().body(Result.fail(400, "请求体格式错误"));
    }

    /**
     * 必填参数 / 必填表单分段缺失。
     *
     * <p>两个异常一起认领：{@code MissingServletRequestParameterException} 是查询参数
     * （{@code ?type=}），{@code MissingServletRequestPartException} 是 multipart 分段
     * （上传少传了 {@code file}）。后者不认领时会掉进兜底变 500 ——
     * 「前端少传一个字段」这种最普通的调用方错误，会和系统故障混在一起。</p>
     */
    @ExceptionHandler({MissingServletRequestParameterException.class, MissingServletRequestPartException.class})
    public ResponseEntity<Result<?>> handleMissingParameter(Exception e) {
        String name = e instanceof MissingServletRequestParameterException param
                ? param.getParameterName()
                : ((MissingServletRequestPartException) e).getRequestPartName();
        // 注意：slf4j 用 {} 占位，直接把变量名当第二个参数传进去会被丢弃
        String msg = "缺少必要参数：" + name;
        log.warn(msg);
        return ResponseEntity.badRequest().body(Result.fail(400, msg));
    }

    /**
     * 唯一索引冲突兜底。
     *
     * <p>正常的业务代码应当在 Service 层主动 catch 并转成语义化业务码（例如标签重名转 2003）。
     * 走到这里说明**漏捕获了**，是实现缺陷，所以回 500 而不是掩盖成成功。</p>
     */
    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<Result<?>> handleDuplicateKeyException(DuplicateKeyException e) {
        log.error("唯一索引冲突未被业务层捕获，请检查 Service 是否漏了 try-catch：{}", e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Result.fail(500, "数据冲突"));
    }

    /**
     * 接口路径不存在（Spring 6 把静态资源与无映射请求统一成这个异常）。
     *
     * <p>修之前它被兜底的 {@code Exception} handler 吃成了 code 500 + HTTP 200，
     * 导致联调时"路径写错"和"服务真炸了"长得一模一样，极难排查。这里显式认领成 404。</p>
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Result<?>> handleNoResourceFoundException(NoResourceFoundException e) {
        log.warn("接口不存在：{}", e.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Result.fail(404, "接口不存在"));
    }

    private String describe(FieldError error) {
        return error.getField() + ": " + error.getDefaultMessage();
    }
}
