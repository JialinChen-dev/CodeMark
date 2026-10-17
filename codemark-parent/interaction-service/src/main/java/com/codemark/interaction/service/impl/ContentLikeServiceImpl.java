package com.codemark.interaction.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.result.Result;
import com.codemark.interaction.dto.LikeResultVO;
import com.codemark.interaction.entity.ContentLike;
import com.codemark.interaction.mapper.ContentLikeMapper;
import com.codemark.interaction.service.ContentLikeService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 点赞实现（Day21 L1）。
 */
@Service
public class ContentLikeServiceImpl extends ServiceImpl<ContentLikeMapper, ContentLike>
        implements ContentLikeService {

    private final ContentFeignClient contentFeignClient;

    public ContentLikeServiceImpl(ContentFeignClient contentFeignClient) {
        this.contentFeignClient = contentFeignClient;
    }

    /**
     * 三层防线，各管一件事（ADR-018 决策 B）：
     * <ol>
     * <li><b>前置查询</b> —— 性能优化。已点过就直接返回，省一次「插入尝试 + 异常构造」。
     * 实测冲突率 99.95% 时 112 us vs 487 us，快约 4 倍。<b>它不保证正确性。</b></li>
     * <li><b>唯一索引兜底</b> —— 唯一正确性来源。{@code uk_content_user(content_id, user_id)}
     * 冲突时 MySQL errno 1062 → {@link DuplicateKeyException}。
     * 前置查询是 TOCTOU：两个并发请求都查到 count=0，然后都往下走。
     * 只有数据库能原子地判定「这个组合已经存在」。</li>
     * <li><b>捕获 1062 翻译成语义</b> —— 冲突不是错误，是「目标状态已达成」。
     * 吞掉它并返回成功；<b>关键是吞掉之后绝不能再改计数</b>，
     * 因为把行插进去的那个请求已经加过了。</li>
     * </ol>
     *
     * <p>
     * 为什么计数不在这里改：{@code like_count} 在 content_db，点赞行在 interaction_db，
     * <b>跨库没有事务</b>。所以顺序定成「先落点赞行、再改计数」—— 宁可少不错：
     * 少计数可以靠 Day33 对账补上，多计数只能重算。
     * </p>
     */
    @Override
    public LikeResultVO like(Long contentId, Long userId) {
        if (isLiked(contentId, userId)) {
            // 已经点过：不插入、不改计数，只把当前计数读回来给前端
            return new LikeResultVO(true, readLikeCount(contentId));
        }
        if (!insertLikeRow(contentId, userId)) {
            // 并发窗口：另一个请求刚插进去、并且已经加过计数了。
            // 这里再 +1 就双加了，所以只读计数不加。
            return new LikeResultVO(true, readLikeCount(contentId));
        }
        return new LikeResultVO(true, addLikeCount(contentId));
    }

    @Override
    public LikeResultVO unlike(Long contentId, Long userId) {
        if (!removeLikeRow(contentId, userId)) {
            // 本来就没点过：幂等返回，且一个计数都不动
            return new LikeResultVO(false, readLikeCount(contentId));
        }
        return new LikeResultVO(false, decreaseLikeCount(contentId));
    }

    @Override
    public boolean isLiked(Long contentId, Long userId) {
        return countLikeRow(contentId, userId) > 0;
    }

    /**
     * 批量查已点赞的 contentId 子集（content-service 填详情 liked 用）。
     *
     * <p>
     * 空入参短路：{@code IN ()} 是 SQL 语法错误而非「没命中」，
     * 空集合是正常输入（列表页一页可能全是未登录内容），不该惊动数据库。
     * </p>
     *
     * <p>
     * 不查库的空集合也顺手把 userId 为 null 挡在外面 —— 未登录的 caller
     * 应该由 content-service 短路，不该走到这里。
     * </p>
     */
    @Override
    public List<Long> listLikedContentIds(Long userId, List<Long> contentIds) {
        if (userId == null || contentIds == null || contentIds.isEmpty()) {
            return List.of();
        }
        List<Long> liked = baseMapper.selectLikedContentIds(userId, contentIds);
        return liked == null ? List.of() : liked;
    }

    /**
     * 插入点赞行。返回 {@code false} 表示撞了唯一索引，即并发下已有别的请求插成功。
     *
     * <p>
     * 只 catch {@link DuplicateKeyException}，不 catch Exception ——
     * 连接池耗尽、SQL 语法错这些必须往外抛，吞了就变成「点了赞但没存」且无迹可寻。
     * </p>
     *
     * <p>
     * 为什么返回值决定「还要不要加计数」：唯一索引只在<b>冲突</b>时说明
     * 「插这一行的那个请求已经把计数加过了」。所以冲突路径必须跳过计数修改，
     * 这是三层防线的第三层最容易漏的一环。
     * </p>
     */
    private boolean insertLikeRow(Long contentId, Long userId) {
        ContentLike row = new ContentLike();
        row.setContentId(contentId);
        row.setUserId(userId);
        try {
            baseMapper.insert(row);
            return true;
        } catch (DuplicateKeyException alreadyLikedByConcurrentRequest) {
            return false;
        }
    }

    /** 影响行数才是「本次是否真的删掉了」的真相，比先查再删可靠 */
    private boolean removeLikeRow(Long contentId, Long userId) {
        return baseMapper.delete(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ContentLike>()
                        .eq(ContentLike::getContentId, contentId)
                        .eq(ContentLike::getUserId, userId)) > 0;
    }

    private long countLikeRow(Long contentId, Long userId) {
        return baseMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ContentLike>()
                        .eq(ContentLike::getContentId, contentId)
                        .eq(ContentLike::getUserId, userId));
    }

    private int addLikeCount(Long contentId) {
        return unwrap(contentFeignClient.addLikeCount(contentId, 1));
    }

    private int decreaseLikeCount(Long contentId) {
        return unwrap(contentFeignClient.subLikeCount(contentId));
    }

    private int readLikeCount(Long contentId) {
        return unwrap(contentFeignClient.getLikeCount(contentId));
    }

    /**
     * 服务间调用不会抛异常，只会把失败装进 Result 的 code 里。
     * 这里把 code 还原成异常，让 GlobalExceptionHandler 统一转 HTTP 状态，
     * 而不是让每个调用点各写一遍 if (code != 200)。
     */
    private int unwrap(Result<Integer> result) {
        if (result.isSuccess()) {
            return result.getData();
        }
        ErrorCode errorCode = ErrorCode.of(result.getCode() == null ? -1 : result.getCode());
        if (errorCode == null) {
            // 拿不到对应枚举说明对端返了本工程没收录的 code。
            // 不能当成功返回、也不能原样抛出（文案就丢了），统一按下游不可用处理。
            throw new BusinessException(ErrorCode.DOWNSTREAM_UNAVAILABLE, result.getMsg());
        }
        throw new BusinessException(errorCode);
    }
}