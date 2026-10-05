package com.codemark.content.service.impl;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.feign.ContentStatsVO;
import com.codemark.common.result.PageVO;
import com.codemark.common.utils.UserContext;
import com.codemark.content.dto.ContentCreateDTO;
import com.codemark.content.dto.ContentListQuery;
import com.codemark.content.dto.MineContentsQuery;
import com.codemark.content.dto.PageParams;
import com.codemark.content.entity.Content;
import com.codemark.content.entity.Tag;
import com.codemark.content.entity.VideoMeta;
import com.codemark.content.mapper.ContentMapper;
import com.codemark.content.mapper.TagMapper;
import com.codemark.content.service.AuthorAssembler;
import com.codemark.content.service.ContentService;
import com.codemark.content.service.ContentTagRelService;
import com.codemark.content.service.VideoMetaService;
import com.codemark.content.vo.AuthorBriefVO;
import com.codemark.content.vo.ContentBriefRow;
import com.codemark.content.vo.ContentBriefVO;
import com.codemark.content.vo.ContentDetailVO;
import com.codemark.content.vo.ContentPublishVO;
import com.codemark.content.vo.TagBriefVO;
import com.codemark.content.vo.VideoMetaVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/**
 * 内容主表 服务实现类
 *
 * @author codemark
 * @since 2026-09-10
 */
@Slf4j
@Service
public class ContentServiceImpl extends ServiceImpl<ContentMapper, Content> implements ContentService {

    /** 内容类型：2 = 视频（契约 2.5；1 = 图文）。魔法数字只在这里翻译一次 */
    private static final int TYPE_VIDEO = 2;

    /**
     * 浏览量自增的专用线程池（Day13 决策 4）：计数是详情读的<b>副作用</b>，
     * 失败不该拖垮主响应，也不该占用业务线程池。daemon 线程随 JVM 退出。
     */
    private static final ExecutorService VIEW_COUNT_EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "view-count");
        thread.setDaemon(true);
        return thread;
    });

    private final TagMapper tagMapper;
    private final ContentTagRelService contentTagRelService;
    private final VideoMetaService videoMetaService;
    private final AuthorAssembler authorAssembler;

    public ContentServiceImpl(TagMapper tagMapper,
                              ContentTagRelService contentTagRelService,
                              VideoMetaService videoMetaService,
                              AuthorAssembler authorAssembler) {
        this.tagMapper = tagMapper;
        this.contentTagRelService = contentTagRelService;
        this.videoMetaService = videoMetaService;
        this.authorAssembler = authorAssembler;
    }

    /**
     * 发布内容：content / video_meta（仅视频）/ content_tag_rel 三张表同生共死。
     *
     * <p>事务边界 = 原子操作的边界（Day12 决策 1）：框住全部写序列，
     * 任一步失败整体回滚 —— 只框 insertContent 的话，绑定标签失败就会留下
     * 「不挂在任何标签下、业务上永远查不到」的静默脏数据。
     * {@code rollbackFor} 必须显式配（决策 2）：Spring 默认只回滚
     * RuntimeException/Error，受检异常会照常提交，那是最阴的脏数据来源。</p>
     *
     * <p>主流程一行一个动宾短语（AGENT.md 红线 #1 的 5 行上限）；
     * 所有失败路径都在写之前被卫语句拦下。事务内禁止 Feign/HTTP 等慢 IO ——
     * 事务越长连接占用越久，并发下连接池打满即全服务雪崩。</p>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public ContentPublishVO publish(Long userId, ContentCreateDTO dto) {
        Long uid = requireUser(userId);
        List<Long> tagIds = requireValidRequest(dto);
        Content content = insertContent(uid, dto);
        bindTagsAndVideoMeta(content, dto, tagIds);
        return ContentPublishVO.of(content.getId(), content.getStatus().intValue());
    }

    /**
     * 内容列表（契约 2.2 + Day13 决策 1/2/3/5）：纯读无事务。
     *
     * <p>两段式组装 —— 第一段分页查卡片投影（无 content_text），
     * 第二段收集 userIds/contentIds 各发一次批量查询（作者跨库走一次批量 Feign），
     * 内存 groupingBy 拼装。查询次数与页大小无关，这就是防 N+1。</p>
     */
    @Override
    public PageVO<ContentBriefVO> listBriefs(PageParams params, ContentListQuery query) {
        IPage<ContentBriefRow> page = baseMapper.selectBriefPage(
                Page.of(params.page(), params.size()), query.type(), query.tagId(), query.sort().name());
        return PageVO.of(page, assembleBriefs(page.getRecords()));
    }

    /**
     * 个人主页内容列表（契约 1.9）。查询次数与页大小无关，同 {@link #listBriefs}。
     *
     * <p>作者只有一个人，但 {@code ContentBrief} 契约仍要求卡片带 author 字段
     * （前端按契约渲染，不因「整页都是同一作者」而特殊处理），所以照走一次批量补全 ——
     * 是 1 次，不是 N 次。</p>
     */
    @Override
    public PageVO<ContentBriefVO> pageMineContents(PageParams params, MineContentsQuery query) {
        IPage<ContentBriefRow> page = baseMapper.selectBriefPageByAuthor(
                Page.of(params.page(), params.size()), query.authorId(), query.status());
        return PageVO.of(page, assembleBriefs(page.getRecords()));
    }

    /**
     * 内容详情（契约 2.3 + Day13 决策 6）：卫语句顺序 2001 → 2002 ——
     * 不存在就没资格谈可见性；status≠1 时只有作者本人和管理员可见，
     * 未登录必然非作者（所以是 2002 不是 401）。
     */
    @Override
    public ContentDetailVO getDetail(Long contentId, UserContext requester) {
        Content content = requireExisting(contentId);
        requireVisible(content, requester);
        return toDetail(content);
    }

    /**
     * 写之前的业务校验闸门（@Valid 管不了的两种，Day12 决策 4）：
     * 标签存在性(2008) + 视频跨字段(400)。失败发生在最便宜的时刻 ——
     * 校验失败时库里一个字节都没动，连回滚都不用。
     */
    private List<Long> requireValidRequest(ContentCreateDTO dto) {
        List<Long> tagIds = requireTagsExist(dto.getTagIds());
        ensureVideoFields(dto);
        return tagIds;
    }

    /**
     * 绕过网关直调服务时 ThreadLocal 里没有用户 —— 网关是唯一入口，
     * 这里兜最后一道（业务 401，见异常兜底表）。
     */
    private Long requireUser(Long userId) {
        if (userId == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return userId;
    }

    /**
     * 标签存在性校验，抛 2008（@Valid 管不了要查库的校验，Day12 决策 4）。
     *
     * <p>发生在任何写之前 —— 失败要发生在最便宜的时刻：
     * 校验失败时库里一个字节都没动，连回滚都不用。
     * 1 次 IN 批量查 + 计数比对（反 N+1）；distinct 顺手把 [1,1,2] 收敛成 [1,2]，
     * 防 rel 表出现重复关联。bindTags 内部还会再校验一次（它同时服务编辑路径，
     * 校验不能省）—— 发布侧的预校验换来的是「不进入写路径就失败」。</p>
     */
    private List<Long> requireTagsExist(List<Long> tagIds) {
        if (CollUtil.isEmpty(tagIds)) {
            // 空集合进 IN () 是 SQL 语法错误而不是"没有命中行"，卫语句拦在前面
            return List.of();
        }
        List<Long> distinct = tagIds.stream().distinct().toList();
        long found = tagMapper.selectCount(new LambdaQueryWrapper<Tag>().in(Tag::getId, distinct));
        if (found != distinct.size()) {
            throw new BusinessException(ErrorCode.TAG_NOT_FOUND);
        }
        return distinct;
    }

    /**
     * 跨字段联动校验：type=2 时 videoUrl/duration 必填。
     * 声明式注解是单字段静态规则，表达不了「看 type 的脸色」，归 Service 卫语句。
     */
    private void ensureVideoFields(ContentCreateDTO dto) {
        if (!Objects.equals(dto.getType(), TYPE_VIDEO)) {
            return;
        }
        if (StrUtil.isBlank(dto.getVideoUrl())) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "视频地址不能为空");
        }
        if (dto.getDuration() == null) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "视频时长不能为空");
        }
    }

    /**
     * status 硬编码 0（Day12 决策 5）：发布侧没有任何路径能写出「已发布」。
     * 「先审后发」不靠审核接口的 if，而是靠这里根本给不出 1 —— 让错误状态不可表达。
     */
    private Content insertContent(Long uid, ContentCreateDTO dto) {
        Content c = new Content();
        c.setUserId(uid);
        c.setTitle(dto.getTitle());
        c.setType(dto.getType().byteValue());
        c.setContentText(dto.getContentText());
        c.setCoverUrl(dto.getCoverUrl());
        c.setStatus((byte) 0);
        save(c);
        return c;
    }

    /**
     * 主表之外的两笔附属写：视频元数据落 video_meta（契约 2.5：MVP 不转码，
     * 时长由前端浏览器读好传来），标签关联委托给共用的 bindTags
     * （发布时旧关联为空集，差集天然全插，Day12 决策 6）。
     * 同一个事务框内，任一失败两笔一起回滚。
     */
    private void bindTagsAndVideoMeta(Content content, ContentCreateDTO dto, List<Long> tagIds) {
        saveVideoMeta(content.getId(), dto);
        contentTagRelService.bindTags(content.getId(), tagIds);
    }

    /**
     * 视频元数据落 video_meta。图文直接跳过 —— 传来的 video 字段一律忽略，不给写入通道。
     */
    private void saveVideoMeta(Long contentId, ContentCreateDTO dto) {
        if (!Objects.equals(dto.getType(), TYPE_VIDEO)) {
            return;
        }
        VideoMeta meta = new VideoMeta();
        meta.setContentId(contentId);
        meta.setVideoUrl(dto.getVideoUrl());
        meta.setDuration(dto.getDuration());
        meta.setResolution(dto.getResolution());
        meta.setFileSize(dto.getFileSize());
        videoMetaService.save(meta);
    }

    // ---------- 统计（契约 1.6） ----------

    @Override
    public List<ContentStatsVO> statsByUserIds(List<Long> userIds) {
        // 空入参短路：IN () 是语法错误，且没必要为「查 0 个人」惊动数据库。
        // 与 mapTagsByContentIds 同一道防御 —— 空集合是正常输入，不是异常。
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyList();
        }
        return baseMapper.selectStatsByUserIds(userIds);
    }

    // ---------- 点赞计数（Day21，ADR-018 决策 B） ----------

    @Override
    public int addLikeCount(Long id, int delta) {
        // 影响行数是判据：0 = 这条内容不存在。不能靠「先查存在再改」——
        // 那是 TOCTOU，而且一次交互两次 SQL；UPDATE 自己会告诉你有没有命中。
        if (baseMapper.addLikeCount(id, delta) == 0) {
            throw new BusinessException(ErrorCode.CONTENT_NOT_FOUND);
        }
        return readCountOrZero(id);
    }

    @Override
    public int subLikeCount(Long id) {
        // 影响 0 行有两种可能：内容不存在，或计数已经是 0。
        // 两者对调用方的意义完全不同（前者 404，后者成功返回 0），所以必须回读一次。
        if (baseMapper.subLikeCountWherePositive(id) == 0 && !exists(id)) {
            throw new BusinessException(ErrorCode.CONTENT_NOT_FOUND);
        }
        return readCountOrZero(id);
    }

    @Override
    public int getLikeCount(Long id) {
        return readCountOrZero(id);
    }

    @Override
    public boolean exists(Long id) {
        // 复用 selectLikeCount：它对不存在返回 null，正好就是「存在与否」的判据，
        // 不需要为了这个布尔再写一条 SELECT
        return baseMapper.selectLikeCount(id) != null;
    }

    /** 计数不存在时给 0 而不是抛异常：只读接口的调用方要数字，不要异常 */
    private int readCountOrZero(Long id) {
        Integer count = baseMapper.selectLikeCount(id);
        return count == null ? 0 : count;
    }

    // ---------- 列表（Day13） ----------

    /**
     * 两段式的内存拼装段：作者 1 次批量 Feign + 标签 1 次 IN 查询，
     * 之后纯内存映射。任何一段放进循环就是 N+1。
     */
    private List<ContentBriefVO> assembleBriefs(List<ContentBriefRow> rows) {
        Map<Long, AuthorBriefVO> authors = authorAssembler.byIds(
                rows.stream().map(ContentBriefRow::getUserId).collect(Collectors.toSet()));
        Map<Long, List<TagBriefVO>> tags = contentTagRelService.mapTagsByContentIds(
                rows.stream().map(ContentBriefRow::getId).toList());
        return rows.stream().map(row -> toBrief(row, authors, tags)).toList();
    }

    private ContentBriefVO toBrief(ContentBriefRow row,
                                   Map<Long, AuthorBriefVO> authors,
                                   Map<Long, List<TagBriefVO>> tags) {
        ContentBriefVO vo = new ContentBriefVO();
        fillBrief(vo, row, authors, tags);
        return vo;
    }

    private void fillBrief(ContentBriefVO vo,
                           ContentBriefRow row,
                           Map<Long, AuthorBriefVO> authors,
                           Map<Long, List<TagBriefVO>> tags) {
        vo.setId(row.getId());
        vo.setTitle(row.getTitle());
        vo.setType(row.getType());
        vo.setCoverUrl(row.getCoverUrl());
        vo.setStatus(row.getStatus());
        vo.setViewCount(row.getViewCount());
        vo.setLikeCount(row.getLikeCount());
        vo.setCommentCount(row.getCommentCount());
        vo.setCreatedAt(row.getCreatedAt());
        // 作者查不到时 assembler 已落占位（user-service 降级），这里不做第二次兜底
        vo.setAuthor(authors.get(row.getUserId()));
        vo.setTags(tags.getOrDefault(row.getId(), List.of()));
    }

    // ---------- 详情（Day13） ----------

    /** 2001 在前：不存在就没资格谈可见性 */
    private Content requireExisting(Long contentId) {
        Content content = getById(contentId);
        if (content == null) {
            throw new BusinessException(ErrorCode.CONTENT_NOT_FOUND);
        }
        return content;
    }

    /**
     * status=1 人人可见；否则仅作者本人/管理员。请求者为 null（未登录）时
     * 必然非作者 → 2002。管理员用 token 角色提示值（MVP 口径，见 Day13 显式假设；
     * /api/admin/** 路径才强制查库复核）。
     */
    private void requireVisible(Content content, UserContext requester) {
        if (content.getStatus() == 1) {
            return;
        }
        boolean authorOrAdmin = requester != null
                && (Objects.equals(requester.getUserid(), content.getUserId())
                || (requester.getRoles() != null && requester.getRoles().contains(AuthHeaders.ROLE_ADMIN)));
        if (!authorOrAdmin) {
            throw new BusinessException(ErrorCode.CONTENT_FORBIDDEN);
        }
    }

    private ContentDetailVO toDetail(Content content) {
        ContentDetailVO vo = new ContentDetailVO();
        ContentBriefRow row = toRow(content);
        Map<Long, AuthorBriefVO> authors = authorAssembler.byIds(List.of(row.getUserId()));
        Map<Long, List<TagBriefVO>> tags = contentTagRelService.mapTagsByContentIds(List.of(content.getId()));
        fillBrief(vo, row, authors, tags);
        fillDetailExtras(vo, content);
        return vo;
    }

    private void fillDetailExtras(ContentDetailVO vo, Content content) {
        vo.setContentText(content.getContentText());
        vo.setVideo(videoOf(content));
        vo.setLiked(false);
        vo.setAuthorFollowed(false);
        incrementViewCountAsync(content.getId());
    }

    /** 详情才是查大字段的读模型 —— content_text 只在这里离开数据库 */
    private ContentBriefRow toRow(Content content) {
        ContentBriefRow row = new ContentBriefRow();
        row.setId(content.getId());
        row.setUserId(content.getUserId());
        row.setTitle(content.getTitle());
        row.setType(content.getType() == null ? null : content.getType().intValue());
        row.setCoverUrl(content.getCoverUrl());
        row.setStatus(content.getStatus() == null ? null : content.getStatus().intValue());
        row.setViewCount(content.getViewCount());
        row.setLikeCount(content.getLikeCount());
        row.setCommentCount(content.getCommentCount());
        row.setCreatedAt(content.getCreatedAt());
        return row;
    }

    /**
     * 图文没有 video 对象（契约 2.3：type=2 才存在）。video_meta 与 content 1:1
     * （发布路径保证只插一行）。
     */
    private VideoMetaVO videoOf(Content content) {
        if (!Objects.equals(content.getType() == null ? null : content.getType().intValue(), TYPE_VIDEO)) {
            return null;
        }
        VideoMeta meta = videoMetaService.getOne(
                new LambdaQueryWrapper<VideoMeta>().eq(VideoMeta::getContentId, content.getId()));
        return meta == null ? null : VideoMetaVO.from(meta);
    }

    // ---------- 浏览量（Day13 决策 4） ----------

    /**
     * 异步副作用：详情接口的职责是读，计数失败不该拖垮主响应。
     * {@code view_count = view_count + 1} 是单语句原子自增 —— 行锁内完成读和写，
     * 并发 N 次精确 +N；先查再写覆盖是读改写竞态，并发必丢更新。
     */
    private void incrementViewCountAsync(Long contentId) {
        CompletableFuture.runAsync(() -> incrementViewCount(contentId), VIEW_COUNT_EXECUTOR);
    }

    private void incrementViewCount(Long contentId) {
        try {
            lambdaUpdate()
                    .eq(Content::getId, contentId)
                    .setSql("view_count = view_count + 1")
                    .update();
        } catch (Exception e) {
            // 计数是展示值不是结算值：丢一次可容忍，日志留给排障
            log.debug("浏览量自增失败（可容忍）contentId={}", contentId, e);
        }
    }
}
