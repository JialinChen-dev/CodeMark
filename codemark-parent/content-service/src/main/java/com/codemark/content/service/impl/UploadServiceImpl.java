package com.codemark.content.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.content.config.UploadLimitsProperties;
import com.codemark.content.dto.UploadType;
import com.codemark.content.service.UploadService;
import com.codemark.content.util.FileMagic;
import com.codemark.content.vo.UploadVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.TRUNCATE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * 单片上传实现（cover / avatar），契约见 {@code frontend/docs/api.md} 2.9.1。
 *
 */
@Slf4j
@Service
public class UploadServiceImpl implements UploadService {

    private static final int BUFFER_SIZE = 8192;
    private static final String TMP_SUFFIX = ".part";

    /** 目录层级与返回 URL 共用这一个格式串：改一处，落盘路径和 /media/... 同时变，不会漂移 */
    private static final DateTimeFormatter YEAR_MONTH = DateTimeFormatter.ofPattern("yyyy/MM");

    private final Path root;
    /** 上限来自配置（漂移点 P6）：不再从这个类或 UploadType 里读死数字 */
    private final UploadLimitsProperties limits;

    /**
     * @param rootDir 存储根目录，来自配置 {@code codemark.upload.root}。
     *                构造期就定型（绝对化 + normalize），之后每次比对都不用再处理 {@code .} / {@code ..}。
     * @param limits  上传上限，来自 {@code codemark.upload.limits.*}（.env 的 UPLOAD_*）
     */
    public UploadServiceImpl(@Value("${codemark.upload.root}") String rootDir,
            UploadLimitsProperties limits) {
        this.root = Path.of(rootDir).toAbsolutePath().normalize();
        this.limits = limits;
    }

    @Override
    public UploadVO upload(MultipartFile file, String type) throws IOException {
        UploadType uploadType = requireType(type);
        //验证是否为空
        requireFile(file);
        //验证文件大小
        checkSize(file, uploadType);
        //文件类型合规
        String ext = sniffType(file, uploadType);

        // 日期与 UUID 各只调一次：同一份请求里出现两个不同的「今天」或「uuid」，
        // 目录和文件名就会对不上（跨零点、跨重试时这是真实会发生的）
        LocalDate today = LocalDate.now();
        String yearMonth = YEAR_MONTH.format(today);
        String uuid = UUID.randomUUID().toString();

        String storeName = buildStoreName(uuid, ext);
        Path dest = resolveDest(uploadType, yearMonth, storeName);
        long written = writeAtomically(file, dest, maxBytesOf(uploadType));

        return UploadVO.of("/media/" + uploadType.getValue() + "/" + yearMonth + "/" + storeName,
                storeName, written);
    }

    /**
     * 关 ⓪：type 收敛成枚举。未知类型 2006；已知但不能单片上传的（video）400。
     */
    private UploadType requireType(String raw) {
        UploadType type = UploadType.of(raw);
        if (type == null) {
            throw new BusinessException(ErrorCode.FILE_TYPE_UNSUPPORTED);
        }
        if (type.isChunkOnly()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    type.getValue() + " 请走分片上传接口");
        }
        return type;
    }

    /** 关 ⓪ 的另一半：空文件属于参数层，400，不新造业务码 */
    private void requireFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "上传文件不能为空");
        }
    }

    /**
     * 关 ①：大小（快速失败）。
     *
     * <p>这里读的是客户端声明的 {@code getSize()}，它<b>可以撒谎</b> ——
     * 所以它不是真正的防线，只是「别为明显超限的请求白干活」。
     * 真正的上限在 {@link #copyBounded} 里按真实写入字节数判定。</p>
     */
    private void checkSize(MultipartFile file, UploadType type) {
        if (file.getSize() > maxBytesOf(type)) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
        }
    }

    /**
     * 类型的上限映射（漂移点 P6）。
     *
     * <p>video 的「总量上限」与 cover/avatar 的「单片上限」不是同一个配置项，不能共用一个数 ——
     * 混在一起的后果是「用 10MB 去卡总量，用户传个 50MB 视频就被拒」这种反向错误。</p>
     */
    private long maxBytesOf(UploadType type) {
        return type == UploadType.VIDEO ? limits.videoMaxBytes() : limits.singleMaxBytes();
    }

    /**
     * 关 ②：真类型。只看文件头字节，不看文件名、不看 Content-Type —— 这两样都是客户端给的。
     */
    private String sniffType(MultipartFile file, UploadType type) throws IOException {
        byte[] head;
        // readNBytes 而不是 read：read 允许「读到多少算多少」，只读到 3 字节时会把 JPEG 判成未知
        try (InputStream in = file.getInputStream()) {
            head = in.readNBytes(FileMagic.HEAD_LEN);
        }
        String ext = FileMagic.sniff(head);
        if (ext == null || !type.allows(ext)) {
            throw new BusinessException(ErrorCode.FILE_TYPE_UNSUPPORTED);
        }
        return ext;
    }

    /**
     * 关 ③：文件名完全由服务端生成。
     *
     * <p>这是防路径穿越的<b>主防线</b>：文件名里没有原始文件名的任何一个字符，
     * 也就没有 {@code ../}、没有中文与空格、没有同名覆盖。
     * 扩展名取自嗅探结论而非原始后缀 —— 后者是客户端喂的。</p>
     */
    private String buildStoreName(String uuid, String ext) {
        return uuid + "." + ext;
    }

    /**
     * 关 ④：落盘路径。normalize 之后必须仍在存储根之内，否则拒绝。
     *
     * <p>用 {@code Path.startsWith} 而不是字符串前缀比较：
     * {@code /data/media-evil".startsWith("/data/media")} 是 true，但那是另一个目录 ——
     * 字符串比较是前缀匹配，不是越界检查。</p>
     */
    private Path resolveDest(UploadType type, String yearMonth, String storeName) {
        Path dest = root.resolve(type.getValue())
                .resolve(yearMonth)
                .resolve(storeName)
                .normalize();
        if (!dest.startsWith(root)) {
            throw new IllegalStateException("存储路径越出根目录：" + dest);
        }
        return dest;
    }

    /**
     * 原子落盘：临时文件写完整 → 改名到位。任何一步失败都删掉临时文件。
     */
    private long writeAtomically(MultipartFile file, Path dest, long maxBytes) throws IOException {
        Files.createDirectories(dest.getParent());
        Path tmp = dest.resolveSibling(dest.getFileName() + TMP_SUFFIX);

        long written;
        try (InputStream in = file.getInputStream();
             OutputStream out = new BufferedOutputStream(
                     Files.newOutputStream(tmp, CREATE, TRUNCATE_EXISTING, WRITE))) {
            written = copyBounded(in, out, maxBytes);
        } catch (IOException | RuntimeException e) {
            deleteQuietly(tmp);
            throw e;
        }

        try {
            moveIntoPlace(tmp, dest);
        } catch (IOException e) {
            deleteQuietly(tmp);
            throw e;
        }
        return written;
    }

    /**
     * 边写边数，超限立刻停 —— 这是大小的真实防线（{@code getSize()} 是客户端声明的，可伪造）。
     */
    private long copyBounded(InputStream in, OutputStream out, long maxBytes) throws IOException {
        long written = 0;
        byte[] buffer = new byte[BUFFER_SIZE];
        int n;
        while ((n = in.read(buffer)) != -1) {
            written += n;
            if (written > maxBytes) {
                throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
            }
            out.write(buffer, 0, n);
        }
        return written;
    }

    private void moveIntoPlace(Path tmp, Path dest) throws IOException {
        try {
            Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            // 跨文件系统（根目录挂在别的盘 / NFS）时 OS 不支持原子重命名。
            // 退化成普通 move：UUID 命名保证目标不存在，不会覆盖既有文件。
            Files.move(tmp, dest);
        }
    }

    /** 清理失败残留。删不掉只记日志 —— 此时更要紧的是把原始异常抛回给调用方 */
    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("删除临时文件失败，需人工清理：{}", path, e);
        }
    }
}
