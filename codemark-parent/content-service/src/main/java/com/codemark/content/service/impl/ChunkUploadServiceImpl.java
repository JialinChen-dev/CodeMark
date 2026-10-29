package com.codemark.content.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.content.config.UploadLimitsProperties;
import com.codemark.content.dto.ChunkInitRequest;
import com.codemark.content.entity.ChunkPart;
import com.codemark.content.entity.ChunkStatus;
import com.codemark.content.entity.ChunkTask;
import com.codemark.content.mapper.ChunkPartMapper;
import com.codemark.content.mapper.ChunkTaskMapper;
import com.codemark.content.service.ChunkUploadService;
import com.codemark.content.vo.ChunkInitVO;
import com.codemark.content.vo.ChunkUploadVO;
import com.codemark.content.vo.UploadVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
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
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.TRUNCATE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * 分片上传实现（init / 收分片 / merge 三段流程）。
 * 这里没有锁，是刻意的：唯一索引与 CAS 就是乐观锁，正确性由数据库裁决 ——
 * 加锁反而把「担保人」从数据库换成锁组件，是倒退（Day11 标签去重已确立的原则）。
 */
@Slf4j
@Service
public class ChunkUploadServiceImpl implements ChunkUploadService {

    /** uploadId 的白名单。字符集里没有 {@code .} 也没有 {@code /}，是防路径穿越的主防线 */
    private static final Pattern UPLOAD_ID = Pattern.compile("^[0-9a-f]{32}$");

    private static final int BUFFER_SIZE = 8192;
    private static final long EXPIRE_HOURS = 24;

    private static final String PART_SUFFIX = ".part";
    private static final String TMP_SUFFIX = ".tmp";
    private static final Pattern PART_INDEX = Pattern.compile("\\d{1,9}");

    /** 目录层级与返回 URL 共用这一个格式串：改一处，落盘路径和 /media/... 同时变，不会漂移 */
    private static final DateTimeFormatter YEAR_MONTH = DateTimeFormatter.ofPattern("yyyy/MM");

    private final Path chunkRoot;
    private final Path videoRoot;
    private final ChunkTaskMapper taskMapper;
    private final ChunkPartMapper partMapper;
    /** 上限来自配置（漂移点 P6）：总量 / 单片 / 分片数不再各写一个常量 */
    private final UploadLimitsProperties limits;

    /**
     * @param chunkRoot 分片临时目录，来自配置 {@code codemark.upload.chunk-root}
     * @param videoRoot 合并后视频目录，来自配置 {@code codemark.upload.video-root}
     *                  两个都在构造期绝对化 + normalize，之后每次比对都不用再处理 {@code .} / {@code ..}
     * @param limits    总量 / 单片 / 分片数上限，来自 {@code codemark.upload.limits.*}（.env 的 UPLOAD_*）
     */
    public ChunkUploadServiceImpl(@Value("${codemark.upload.chunk-root}") String chunkRoot,
                                  @Value("${codemark.upload.video-root}") String videoRoot,
                                  ChunkTaskMapper taskMapper,
                                  ChunkPartMapper partMapper,
                                  UploadLimitsProperties limits) {
        this.chunkRoot = Path.of(chunkRoot).toAbsolutePath().normalize();
        this.videoRoot = Path.of(videoRoot).toAbsolutePath().normalize();
        this.taskMapper = taskMapper;
        this.partMapper = partMapper;
        this.limits = limits;
    }

    // ==================== ① 初始化 ====================

    @Override
    public ChunkInitVO init(Long userId, ChunkInitRequest req) {
        requireVideoType(req.type());
        requireMp4Name(req.fileName());
        requireTotalSize(req.fileSize());
        requireChunkSize(req.chunkSize());
        requireChunkCount(req);

        // 过期时间只取一次：insertTask 写库与响应回显必须用同一个值，
        // 否则前端显示的到期时间和数据库里的能差出几毫秒，排查时对不上
        LocalDateTime expireAt = LocalDateTime.now().plusHours(EXPIRE_HOURS);
        String uploadId = UUID.randomUUID().toString().replace("-", "");
        insertTask(userId, uploadId, req, expireAt);
        return ChunkInitVO.of(uploadId, List.of(), expireAt.toString());
    }

    private void requireVideoType(String type) {
        if (!"video".equals(type)) {
            throw new BusinessException(ErrorCode.FILE_TYPE_UNSUPPORTED);
        }
    }

    /** 只看后缀，且只看后缀 —— 内容是否真的是 mp4 由发布前的嗅探负责（2.9.1 那套） */
    private void requireMp4Name(String fileName) {
        // Locale.ROOT：默认 toLowerCase 受 JVM 默认语言影响（土耳其语下 I → ı），
        // 换台机器就行为不同的代码不值得省这几个字符
        if (fileName == null || !fileName.toLowerCase(Locale.ROOT).endsWith(".mp4")) {
            throw new BusinessException(ErrorCode.FILE_TYPE_UNSUPPORTED);
        }
    }

    /**
     * 总大小必须最先校验：它是后面所有校验的基准，
     * 且超限请求不该再花力气算分片数。
     */
    private void requireTotalSize(long fileSize) {
        if (fileSize <= 0 || fileSize > limits.videoMaxBytes()) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
        }
    }

    /** 单片上限：也是 Spring {@code max-file-size} 要对齐的那一层；具体数字来自配置 */
    private void requireChunkSize(long chunkSize) {
        if (chunkSize <= 0 || chunkSize > limits.chunkMaxBytes()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "分片大小应在 1~" + limits.getChunkMaxMb() + "MB 之间");
        }
    }

    private void requireChunkCount(ChunkInitRequest req) {
        if (req.totalChunks() <= 0 || req.totalChunks() > limits.getMaxChunks()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "分片总数超出允许范围");
        }
        long expected = (req.fileSize() + req.chunkSize() - 1) / req.chunkSize();
        if (req.totalChunks() != expected) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "分片总数应为 " + expected + "，实际为 " + req.totalChunks());
        }
    }

    private void insertTask(Long userId, String uploadId, ChunkInitRequest req, LocalDateTime expireAt) {
        ChunkTask task = new ChunkTask();
        task.setUploadId(uploadId);
        task.setUserId(userId);
        task.setFileName(req.fileName());
        task.setFileSize(req.fileSize());
        task.setChunkSize(req.chunkSize());
        task.setTotalChunks(req.totalChunks());
        task.setStatus(ChunkStatus.UPLOADING.getCode());
        task.setExpireAt(expireAt);
        taskMapper.insert(task);
    }

    // ==================== ② 上传分片 ====================

    /**
     * 收一片。三条铁律之一：<b>先写盘、后记账</b> —— 两种顺序的失败态代价不对称：
     * 先记账后写盘，崩溃留下「库里有、盘上没有」→ 合并时 NoSuchFile → 整个任务报废；
     * 反过来留下「盘上有、库里没记」→ 重传这一片即可。
     */
    @Override
    public ChunkUploadVO uploadChunk(Long userId, String uploadId, int chunkIndex, MultipartFile file)
            throws IOException {
        String safeId = requireUploadId(uploadId);
        ChunkTask task = requireUploadingTask(safeId, userId);
        requireChunkIndex(chunkIndex, task.getTotalChunks());
        requirePartSize(file);

        Path dir = chunkDir(safeId);
        Files.createDirectories(dir);
        // 幂等快速路径：断点续传与超时重试都会重发同一片，先花一次本地 stat 省掉一整片写盘。
        // 注意它只是省 IO，不是正确性的保证 —— 正确性在「随机 tmp + ATOMIC_MOVE」与数据库唯一索引。
        Path part = dir.resolve(chunkIndex + PART_SUFFIX);
        if (!Files.exists(part)) {
            long written = writePartAtomically(task, chunkIndex, file, dir);
            recordPart(safeId, chunkIndex, written);
        }
        return ChunkUploadVO.of(safeId, chunkIndex, countReceived(safeId));
    }

    /** 不匹配白名单直接拒，一次库都不查 —— 这比「查了发现没有」更省，也更安全 */
    private String requireUploadId(String raw) {
        if (raw == null || !UPLOAD_ID.matcher(raw).matches()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "uploadId 不合法");
        }
        return raw;
    }

    private ChunkTask requireUploadingTask(String uploadId, Long userId) {
        ChunkTask task = requireOwnedTask(uploadId, userId);
        if (task.getStatus() != ChunkStatus.UPLOADING.getCode()) {
            throw new BusinessException(ErrorCode.UPLOAD_STATE_NOT_ALLOWED, "任务已不在接收分片状态");
        }
        return task;
    }

    /** 跨用户用 2009（404 语义）而不是 403：403 等于告诉对方这个 uploadId 确实存在 */
    private ChunkTask requireOwnedTask(String uploadId, Long userId) {
        ChunkTask task = taskMapper.selectByUploadId(uploadId, LocalDateTime.now());
        if (task == null || !Objects.equals(task.getUserId(), userId)) {
            throw new BusinessException(ErrorCode.UPLOAD_TASK_NOT_FOUND);
        }
        return task;
    }

    /** 越界序号在入口就挡掉：放进来只会变成永远合不上的垃圾目录 */
    private void requireChunkIndex(int chunkIndex, int totalChunks) {
        if (chunkIndex < 0 || chunkIndex >= totalChunks) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "分片序号超出范围");
        }
    }

    private void requirePartSize(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "分片内容不能为空");
        }
        if (file.getSize() > limits.chunkMaxBytes()) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
        }
    }

    /**
     * 随机 tmp 后缀是必需的：并发两个请求写同一个 tmp 路径会变成两个流交错写。
     * 改名用 {@code ATOMIC_MOVE + REPLACE_EXISTING}，保证磁盘上的 .part 永远是完整的一片。
     * 三条铁律之二：<b>先写 tmp 再原子改名</b> —— 直接往目标文件写，合并期间（或崩溃后）
     * 半个文件就已经对外可见了。
     */
    private long writePartAtomically(ChunkTask task, int chunkIndex, MultipartFile file, Path dir)
            throws IOException {
        Path tmp = dir.resolve(chunkIndex + PART_SUFFIX + "." + UUID.randomUUID() + TMP_SUFFIX);

        long written;
        try (InputStream in = file.getInputStream();
             OutputStream out = new BufferedOutputStream(
                     Files.newOutputStream(tmp, CREATE, TRUNCATE_EXISTING, WRITE))) {
            written = copyBounded(in, out, limits.chunkMaxBytes());
        } catch (IOException | RuntimeException e) {
            log.warn("写入分片失败：uploadId={}, chunkIndex={}", task.getUploadId(), chunkIndex, e);
            deleteQuietly(tmp);
            throw e;
        }

        try {
            moveIntoPlace(tmp, dir.resolve(chunkIndex + PART_SUFFIX));
        } catch (IOException e) {
            log.warn("分片改名失败：uploadId={}, chunkIndex={}", task.getUploadId(), chunkIndex, e);
            deleteQuietly(tmp);
            throw e;
        }
        return written;
    }

    /**
     * 记账。唯一索引裁决重复：DuplicateKeyException = 已存在，当作成功返回。
     * 失败只影响进度数字，不影响正确性（进度真相在磁盘上），所以不往上抛。
     */
    private void recordPart(String uploadId, int chunkIndex, long size) {
        ChunkPart part = new ChunkPart();
        part.setUploadId(uploadId);
        part.setChunkIndex(chunkIndex);
        part.setSize(size);
        try {
            partMapper.insert(part);
        } catch (DuplicateKeyException e) {
            log.info("分片重复上传，幂等命中：uploadId={}, chunkIndex={}", uploadId, chunkIndex);
        }
    }

    /** 进度数磁盘，不数数据库：存在一个 .part 就一定是完整的一片 */
    private int countReceived(String uploadId) throws IOException {
        Path dir = chunkDir(uploadId);
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(dir)) {
            return (int) files.filter(p -> p.getFileName().toString().endsWith(PART_SUFFIX)).count();
        }
    }

    // ==================== ③ 合并 ====================

    /**
     * 合并。三条铁律之三：<b>状态流转走 CAS</b> —— {@code SELECT status} 再 {@code UPDATE}
     * 有竞态窗口，两个并发 merge 都能通过检查，然后两个流交错写同一个文件
     * （且因为传的是同一片相同内容，总字节数可能完全正确，校验抓不住，接口返回 200，
     * 用户点开是坏的。这类 bug 不可能在测试环境复现）。
     */
    @Override
    public UploadVO merge(Long userId, String uploadId) throws IOException {
        String safeId = requireUploadId(uploadId);
        ChunkTask task = requireOwnedTask(safeId, userId);
        if (task.getStatus() == ChunkStatus.MERGED.getCode()) {
            return mergedResult(task);
        }
        requireMergingCas(safeId);
        int[] indexes = listChunkIndexes(safeId);
        requireComplete(task, indexes);
        return writeMergedFile(task, indexes);
    }

    private UploadVO mergedResult(ChunkTask task) {
        String url = task.getUrl();
        return UploadVO.of(url, url.substring(url.lastIndexOf('/') + 1), task.getFileSize());
    }

    /** 影响行数 == 1 才算抢到。0 = 已被并发请求抢走或状态不对 */
    private void requireMergingCas(String uploadId) {
        if (taskMapper.markMerging(uploadId) != 1) {
            throw new BusinessException(ErrorCode.UPLOAD_STATE_NOT_ALLOWED, "任务正在合并中");
        }
    }

    /**
     * 合并前的完整性校验：<b>数量对 ≠ 内容对</b>。
     * 数量校验给出准确语义，序号连续性才是正确性防线 —— 它拦的是「凑够了片数但缺了中间某一片」。
     *
     * <p>
     * <b>失败必须把任务放回 UPLOADING</b>：缺片是可以补的。若让它停在 MERGING，
     * 用户补完那一片再 merge 会被 {@code requireMergingCas} 挡成 2011 ——
     * 「返回 2010 说你少了一片」然后又不让人补，等于把用户锁死。
     * 字节数不符则不放回（那种情况文件本身不可信，补片也没用，应重新 init）。
     * </p>
     */
    private void requireComplete(ChunkTask task, int[] indexes) {
        String problem = incompleteReason(indexes, task);
        if (problem == null) {
            return;
        }
        taskMapper.markReopen(task.getUploadId());
        throw new BusinessException(ErrorCode.CHUNK_INCOMPLETE, problem);
    }

    /** 返回 null 表示完整；否则返回给人看的原因 */
    private String incompleteReason(int[] indexes, ChunkTask task) {
        if (indexes.length != task.getTotalChunks()) {
            return "分片数量不符：期望 " + task.getTotalChunks() + "，实际 " + indexes.length;
        }
        for (int i = 0; i < indexes.length; i++) {
            if (indexes[i] != i) {
                return "缺少第 " + i + " 片";
            }
        }
        return null;
    }

    /**
     * 合并 → 落状态 → 清分片目录。
     *
     * <p>
     * <b>{@code markMerged} 的返回值必须检查</b>。它是 CAS，影响 0 行意味着
     * 状态没落成，而此刻文件已经写完 —— 若还当成功返回 200，用户拿到的是
     * 「这次成功、下次 2011」的诡异组合：库里 status 仍是 MERGING、url 为空，
     * 下次 merge 会被 {@code requireMergingCas} 挡成「状态不允许」，
     * 而分片目录已经被删、补片也救不回来。契约写的是
     * 「重复 merge 返回首次结果」，那就必须把这条路径走通。
     * </p>
     */
    private UploadVO writeMergedFile(ChunkTask task, int[] indexes) throws IOException {
        String storeName = UUID.randomUUID() + ".mp4";
        String yearMonth = YEAR_MONTH.format(LocalDate.now());
        String url = "/media/video/" + yearMonth + "/" + storeName;
        long written = mergeIntoPlace(task, indexes, yearMonth, storeName);

        if (taskMapper.markMerged(task.getUploadId(), url) != 1) {
            return resolveLostMergeRace(task, yearMonth, storeName);
        }

        // 先落状态、后清磁盘：状态丢了用户永远拿不到 url（不可容忍），
        // 清理失败还有定时任务兜底（可容忍）。顺序反了就是把容忍度搞反。
        deleteChunkDirQuietly(task.getUploadId());
        return UploadVO.of(url, storeName, written);
    }

    /**
     * 落状态没命中时的两条分支。
     *
     * <p>
     * <b>先删掉本次写出的文件再判定</b>：一旦判定失败，这个文件就是无主的
     * （库里没有它的 url，没有任务能指向它）。留着它不会有人报错、只会一直占盘。
     * </p>
     *
     * <p>
     * 判「已被抢先合并」而不是一律抛错，是因为契约承诺了幂等：用户重试、
     * 狂点提交都可能让第二个请求走到这里，那时它应该拿到首次结果而不是 2011。
     * </p>
     */
    private UploadVO resolveLostMergeRace(ChunkTask task, String yearMonth, String storeName) {
        deleteQuietly(videoRoot.resolve(yearMonth).resolve(storeName));
        deleteChunkDirQuietly(task.getUploadId());

        ChunkTask latest = taskMapper.selectByUploadId(task.getUploadId(), LocalDateTime.now());
        if (latest != null && latest.getStatus() == ChunkStatus.MERGED.getCode()
                && latest.getUrl() != null && !latest.getUrl().isBlank()) {
            log.warn("落状态未命中但任务已是 MERGED，按幂等返回首次结果 uploadId={} url={}",
                    task.getUploadId(), latest.getUrl());
            return mergedResult(latest);
        }

        log.warn("合并后状态异常：落状态影响 0 行且任务非 MERGED uploadId={} 残留文件={}",
                task.getUploadId(), yearMonth + "/" + storeName);
        throw new BusinessException(ErrorCode.UPLOAD_STATE_NOT_ALLOWED, "合并状态异常，请重新上传");
    }

    private long mergeIntoPlace(ChunkTask task, int[] indexes, String yearMonth, String storeName)
            throws IOException {
        Path dir = videoRoot.resolve(yearMonth);
        Path target = dir.resolve(storeName);
        Path tmp = dir.resolve(storeName + TMP_SUFFIX);
        Files.createDirectories(dir);

        long written;
        try (OutputStream out = new BufferedOutputStream(
                Files.newOutputStream(tmp, CREATE, TRUNCATE_EXISTING, WRITE))) {
            written = copyParts(task.getUploadId(), indexes, out);
        } catch (IOException | RuntimeException e) {
            deleteQuietly(tmp);
            throw e;
        }

        // 校验与改名必须在流关闭（自动 flush）之后：缓冲区里还压着 8KB 数据时就 move，
        // 目标文件在那一瞬间是空的 —— 正是「半个文件对外可见」要防的东西。
        // 之前把 move 写在 try-with-resources 块内，靠「fd 跟随 rename」侥幸没出问题，
        // 但那是操作系统行为，不是保证。
        try {
            requireExpectedSize(task, written);
            moveIntoPlace(tmp, target);
        } catch (IOException | RuntimeException e) {
            deleteQuietly(tmp);
            throw e;
        }
        return written;
    }

    /** 按排好序的 int 序号逐一打开 —— 从结果上保证物理顺序，而不是遍历文件名 */
    private long copyParts(String uploadId, int[] indexes, OutputStream out) throws IOException {
        long written = 0;
        byte[] buffer = new byte[BUFFER_SIZE];
        for (int index : indexes) {
            try (InputStream in = Files.newInputStream(chunkDir(uploadId).resolve(index + PART_SUFFIX))) {
                int n;
                while ((n = in.read(buffer)) != -1) {
                    out.write(buffer, 0, n);
                    written += n;
                }
            }
        }
        return written;
    }

    /**
     * 最后一道、也是唯一可信的完整性校验。日志必须带上 uploadId 与期望/实际字节数 ——
     * 否则线上只看到「分片不完整」，没人知道差在哪一片。
     */
    private void requireExpectedSize(ChunkTask task, long written) {
        if (written != task.getFileSize()) {
            log.warn("分片合并字节数不符：uploadId={}, 期望={}, 实际={}",
                    task.getUploadId(), task.getFileSize(), written);
            throw new BusinessException(ErrorCode.CHUNK_INCOMPLETE, "文件大小不符，已回滚");
        }
    }

    private int[] listChunkIndexes(String uploadId) throws IOException {
        Path dir = chunkDir(uploadId);
        if (!Files.isDirectory(dir)) {
            return new int[0];
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(p -> p.getFileName().toString())
                    .filter(name -> name.endsWith(PART_SUFFIX))
                    .map(ChunkUploadServiceImpl::chunkIndexOf)
                    .filter(Objects::nonNull)
                    .mapToInt(Integer::intValue)
                    .sorted()
                    .toArray();
        }
    }

    /** 文件名去掉 .part 后必须是纯数字；非数字是清理残留或外部写入的垃圾，忽略 */
    private static Integer chunkIndexOf(String fileName) {
        String digits = fileName.substring(0, fileName.length() - PART_SUFFIX.length());
        return PART_INDEX.matcher(digits).matches() ? Integer.valueOf(digits) : null;
    }

    private void moveIntoPlace(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            // 跨文件系统时 OS 不支持原子重命名，退化成普通 move —— 临时文件名带 UUID，不会误覆盖
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** 边写边数，超限立刻停：这是大小的真实防线，getSize() 只是声明值 */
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

    /**
     * 清理分片目录。失败只记日志 —— 此时更要紧的是把成功结果返回给用户：
     * 用户传了 2GB 明明成功了，却因为一个文件锁拿到失败，就会重传，磁盘再翻一倍。
     * 残留交给定时任务（扫 24h 前且状态非 UPLOADING 的目录）。
     */
    private void deleteChunkDirQuietly(String uploadId) {
        Path dir = chunkDir(uploadId);
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.toList()) {
                Files.deleteIfExists(p);
            }
            Files.deleteIfExists(dir);
        } catch (IOException | RuntimeException e) {
            log.warn("清理分片目录失败，交给定时任务兜底：uploadId={}", uploadId, e);
        }
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("删除临时文件失败，需人工清理：{}", path, e);
        }
    }

    private Path chunkDir(String uploadId) {
        return chunkRoot.resolve(uploadId);
    }
}
