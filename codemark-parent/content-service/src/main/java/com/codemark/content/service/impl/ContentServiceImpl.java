package com.codemark.content.service.impl;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.cache.CacheChangeType;
import com.codemark.common.event.ContentChangedEvent;
import com.codemark.common.feign.ContentCountRow;
import com.codemark.common.feign.ContentLikeOutcomeVO;
import com.codemark.common.feign.ContentStatsVO;
import com.codemark.common.feign.LikeContextVO;
import com.codemark.common.result.PageVO;
import com.codemark.common.utils.UserContext;
import com.codemark.content.cache.CacheLookup;
import com.codemark.content.cache.ContentCachePayload;
import com.codemark.content.cache.ContentDetailCache;
import com.codemark.content.counter.ContentCounterService;
import com.codemark.content.dto.AdminContentQuery;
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
import com.codemark.content.service.LikeStatusAssembler;
import com.codemark.content.service.VideoMetaService;
import com.codemark.content.service.ViewCountService;
import com.codemark.content.vo.AuthorBriefVO;
import com.codemark.content.vo.ContentBriefRow;
import com.codemark.content.vo.ContentBriefVO;
import com.codemark.content.vo.ContentDetailVO;
import com.codemark.content.vo.ContentPublishVO;
import com.codemark.content.vo.TagBriefVO;
import com.codemark.content.vo.VideoMetaVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

    /** 搜索关键词长度上限（契约 2.10：1–32 字符，trim 后计算） */
    private static final int SEARCH_KEYWORD_MAX = 32;

    private final TagMapper tagMapper;
    private final ContentTagRelService contentTagRelService;
    private final VideoMetaService videoMetaService;
    private final AuthorAssembler authorAssembler;
    private final LikeStatusAssembler likeStatusAssembler;
    private final ContentDetailCache detailCache;
    private final ViewCountService viewCountService;

    /**
     * 搜索总数缓存（Day35-A）。
     *
     * <p>
     * 搜索的 {@code total} 不需要精确到个位：用户看的是「约有多少结果」，
     * 而精确 {@code COUNT(*)} 在 InnoDB 上必须遍历索引，是每请求固定一次的全表聚合。
     * 60 秒内复用同一个关键词的上一次结果，等于把 3 次 DB 降到 2 次。
     * </p>
     *
     * <p>
     * ⚠️ 代价是 total 有最多 60 秒的滞后：期间新增/下架的内容不会被计入。
     * 这**只影响「共 N 条」这个展示值**，不影响当页 records 的真实性 ——
     * 页数与记录数由主查询决定，total 只驱动前端「还有没有下一页」。
     * </p>
     *
     * <p>
     * 用字段初始化而不是构造参数：测试契约是「固定参数构造 + 反射塞字段」，
     * 加构造参数会破坏所有既有测试。
     * </p>
     */
    private final Cache<String, Long> searchTotalCache = Caffeine.newBuilder()
            .maximumSize(500)
            .expireAfterWrite(Duration.ofSeconds(60))
            .build();

    /** 详情缓存（A5）。测试 {@code new} 时传 mock（get 默认 null = miss） */
    public ContentServiceImpl(TagMapper tagMapper,
            ContentTagRelService contentTagRelService,
            VideoMetaService videoMetaService,
            AuthorAssembler authorAssembler,
            LikeStatusAssembler likeStatusAssembler,
            ContentDetailCache detailCache,
            ViewCountService viewCountService) {
        this.tagMapper = tagMapper;
        this.contentTagRelService = contentTagRelService;
        this.videoMetaService = videoMetaService;
        this.authorAssembler = authorAssembler;
        this.likeStatusAssembler = likeStatusAssembler;
        this.detailCache = detailCache;
        this.viewCountService = viewCountService;
    }

    /**
     * 事件发布器（A9 / A10）：写路径只发失效通知，时机与分级收在监听器。
     * 走字段注入而非构造参数 —— 测试契约用「固定参数构造 + 反射塞字段」驱动。
     */
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    /**
     * 点赞计数底座（Day33）。字段注入的理由同 {@link #eventPublisher}：
     * 既有测试用「固定参数构造 + 反射塞字段」驱动，给构造器再加参数会大面积改测试。
     */
    @Autowired
    private ContentCounterService counterService;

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
        // Day35：显式 count 语句。不给 countId 时分页插件会用 JSQLParser 解析原 SQL，
        // 而解析器内部是单线程 Executor —— 实测 10 并发就封顶 229 QPS，
        // 线程全停在 FutureTask.get。给出 countId 后插件直接调用该语句，不进解析器。
        Page<ContentBriefRow> page = Page.of(params.page(), params.size());
        page.setCountId("selectBriefPage_COUNT");
        IPage<ContentBriefRow> result = baseMapper.selectBriefPage(
                page, query.type(), query.tagId(), query.sort().name());
        return PageVO.of(result, assembleBriefs(result.getRecords()));
    }

    /**
     * 内容搜索（契约 2.10）。取数与组装都复用 {@link #listBriefs} 那套 ——
     * 搜索结果的卡片字段必须与首页完全一致，否则用户会看到「搜索页的卡片少个标签」。
     *
     * <p>与列表唯一的差别是<b>排序</b>：列表按时间，搜索按相关性
     * （标题命中优先，见 {@code selectSearchPage} 的 ORDER BY）。</p>
     */
    @Override
    public PageVO<ContentBriefVO> searchBriefs(PageParams params, String keyword) {
        String kw = requireSearchKeyword(keyword);
        Page<ContentBriefRow> page = Page.of(params.page(), params.size());
        // Day35-A：关闭分页插件的 COUNT，改由 searchTotalCache 提供总数。
        //
        // ⚠️ 关掉之后 page.getTotal()/getPages() 恒为 0，PageVO 必须走
        // of(records, total, page, size) 这个重载，不能再用 of(IPage, records)。
        //
        // ⚠️ 若将来要恢复精确总数，必须同时恢复 setCountId("selectSearchPage_COUNT")：
        // 只删这行 setSearchCount(false)，插件会退回 autoCountSql 的 JSQLParser 单线程解析
        // （Day35 实测 10 并发封顶 229 QPS）。
        page.setSearchCount(false);
        IPage<ContentBriefRow> result = baseMapper.selectSearchPage(page, kw);
        long total = searchTotalCache.get(kw, baseMapper::selectSearchPage_COUNT);
        return PageVO.of(assembleBriefs(result.getRecords()), total, params.page(), params.size());
    }

    /**
     * 搜索关键词的卫语句（契约 2.10：1–32 字符，<b>trim 后</b>计算长度）。
     *
     * <h3>⚠️ 为什么 trim 要在这里做，而不是让 SQL 自己忽略</h3>
     * <p>{@code ?keyword=%20%20} 与 {@code ?keyword=} 对用户是同一件事
     * ——「他没输入有效内容」。若把空白直接丢给 SQL，LIKE 会匹配到<b>所有</b>内容
     * （'%' 是通配符，空白 LIKE '%  %' 匹配不到什么，但空串 LIKE '%%' 匹配全部），
     * 于是「没输关键词」会变成「列出全站内容」—— 而契约要求这是 400。</p>
     *
     * <h3>⚠️ 长度按 trim 后算</h3>
     * <p>否则用户粘贴了一段前后带空格的 32 字关键词，会被判成 34 字而 400，
     * 但内容其实刚好在上限内 —— 契约明确要求按 trim 后算。</p>
     */
    private String requireSearchKeyword(String keyword) {
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "搜索关键词不能为空");
        }
        if (kw.length() > SEARCH_KEYWORD_MAX) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "搜索关键词不能超过 " + SEARCH_KEYWORD_MAX + " 个字符");
        }
        return kw;
    }

    /**
     * 个人主页内容列表（契约 1.9）。查询次数与页大小无关，同 {@link #listBriefs}。
     *
     * <p>
     * 作者只有一个人，但 {@code ContentBrief} 契约仍要求卡片带 author 字段
     * （前端按契约渲染，不因「整页都是同一作者」而特殊处理），所以照走一次批量补全 ——
     * 是 1 次，不是 N 次。
     * </p>
     */
    @Override
    public PageVO<ContentBriefVO> pageMineContents(PageParams params, MineContentsQuery query) {
        // 显式 count：不加会走 autoCountSql → JSQLParser 单线程解析（实测 229 QPS 封顶）。
        Page<ContentBriefRow> page = Page.of(params.page(), params.size());
        page.setCountId("selectBriefPageByAuthor_COUNT");
        IPage<ContentBriefRow> result = baseMapper.selectBriefPageByAuthor(
                page, query.authorId(), query.status());
        return PageVO.of(result, assembleBriefs(result.getRecords()));
    }

    /**
     * 后台审核列表（契约 4.1）。
     */
    @Override
    public PageVO<ContentBriefVO> pageAdminContents(PageParams params, AdminContentQuery query) {
        // 显式 count：不加会走 autoCountSql → JSQLParser 单线程解析（与公开列表同一瓶颈）。
        Page<ContentBriefRow> page = Page.of(params.page(), params.size());
        page.setCountId("selectAdminPage_COUNT");
        IPage<ContentBriefRow> result = baseMapper.selectAdminPage(
                page,
                // Byte → Integer：状态常量在 ContentStatusMachine 里是 byte，
                // 而 Mapper 的签名收 Integer（与 selectBriefPageByAuthor 保持一致）。
                // 显式转换而不是改其中一边的类型，是为了「状态是 byte」这个决定
                // 只在状态机那一处存在 —— 全库状态列都用 byte 存，宽度一致。
                query.dbStatus() == null ? null : query.dbStatus().intValue(),
                query.keyword());
        return PageVO.of(result, assembleBriefs(result.getRecords()));
    }

    /**
     * 内容详情（契约 2.3 + Day13 决策 6）：卫语句顺序 2001 → 2002 ——
     * 不存在就没资格谈可见性；status≠1 时只有作者本人和管理员可见，
     * 未登录必然非作者（所以是 2002 不是 401）。
     */
    @Override
    public ContentDetailVO getDetail(Long contentId, UserContext requester) {
        // 非法 id 在缓存与 DB 之前拦截，避免为攻击者可控 id 写空标记
        if (contentId == null || contentId <= 0) {
            throw new BusinessException(ErrorCode.CONTENT_NOT_FOUND);
        }
        CacheLookup<ContentCachePayload> lookup = readCacheQuietly(contentId);
        if (lookup.isEmpty()) {
            throw new BusinessException(ErrorCode.CONTENT_NOT_FOUND);
        }
        return lookup.isHit()
                ? detailFromCache(lookup.value(), requester)
                : loadDetailFromDb(contentId, requester);
    }

    /** 缓存组件之外的异常同样当 miss（E6） */
    private CacheLookup<ContentCachePayload> readCacheQuietly(Long contentId) {
        try {
            return detailCache.get(contentId, ContentCachePayload.class);
        } catch (Exception e) {
            log.warn("详情缓存读取异常，按 miss 回源 contentId={} reason={}", contentId, e.getMessage());
            return CacheLookup.miss();
        }
    }

    /** 命中路径：可见性照查（E12），再组装响应 */
    private ContentDetailVO detailFromCache(ContentCachePayload payload, UserContext requester) {
        requireVisible(payload, requester);
        return toDetailFromCache(payload, requester);
    }

    /** 回源：查 DB → 组装 → 回填。2001 回填短 TTL 空值；2002 不回填（E4） */
    private ContentDetailVO loadDetailFromDb(Long contentId, UserContext requester) {
        Content content = requireExistingOrCacheEmpty(contentId);
        requireVisible(content.getStatus() == null ? null : content.getStatus().intValue(),
                content.getUserId(), requester);
        ContentDetailVO vo = toDetail(content, requester);
        detailCache.put(contentId, toPayload(content, vo), detailCache.baseTtl());
        return vo;
    }

    /** 回填载荷：tags / video 取自已组装的 VO，不二次查库 */
    private ContentCachePayload toPayload(Content content, ContentDetailVO vo) {
        ContentCachePayload payload = new ContentCachePayload();
        payload.setId(content.getId());
        payload.setUserId(content.getUserId());
        payload.setTitle(content.getTitle());
        payload.setType(content.getType() == null ? null : content.getType().intValue());
        payload.setStatus(content.getStatus() == null ? null : content.getStatus().intValue());
        payload.setContentText(content.getContentText());
        payload.setLikeCount(content.getLikeCount());
        payload.setCommentCount(content.getCommentCount());
        payload.setCreatedAt(content.getCreatedAt());
        payload.setCoverUrl(content.getCoverUrl());
        payload.setTags(vo.getTags());
        payload.setVideo(vo.getVideo());
        // Day35 P1：作者快照随详情入缓存，命中路径不再发 Feign（原 B7 「作者逐请求取」）
        payload.setAuthor(cacheableAuthor(vo.getAuthor()));
        return payload;
    }

    /**
     * 降级占位不进缓存（Day35 P1 复审）：user-service 抖动时 AuthorAssembler 返回
     * 「已注销用户」，若随详情缓存 30 分钟，服务恢复后仍是占位 —— 降级从
     * 「逐请求可恢复」被固化成「一次故障写死半小时」。所以只有真实昵称才落快照，
     * 占位留 null，下次命中回落 Feign 重新取。
     */
    private static AuthorBriefVO cacheableAuthor(AuthorBriefVO author) {
        if (author == null || AuthorBriefVO.UNKNOWN_NICKNAME.equals(author.getNickname())) {
            return null;
        }
        return author;
    }

    /**
     * 命中组装：content / tag / video 不查（B1）；作者走缓存快照（Day35 P1）；
     * liked 仍逐请求取（B7，匿名短路不发请求）；
     * view_count 基数读 DB，+1 走 Redis 计数（T1）。
     */
    private ContentDetailVO toDetailFromCache(ContentCachePayload payload, UserContext requester) {
        ContentDetailVO vo = new ContentDetailVO();
        vo.setId(payload.getId());
        vo.setTitle(payload.getTitle());
        vo.setType(payload.getType());
        vo.setCoverUrl(payload.getCoverUrl());
        vo.setStatus(payload.getStatus());
        Integer dbBase = baseMapper.selectViewCount(payload.getId());
        vo.setViewCount(viewCountService.incrementAndGet(payload.getId(), dbBase));
        vo.setLikeCount(payload.getLikeCount());
        vo.setCommentCount(payload.getCommentCount());
        vo.setCreatedAt(payload.getCreatedAt());
        vo.setTags(payload.getTags());
        vo.setAuthor(resolveAuthor(payload));
        vo.setContentText(payload.getContentText());
        vo.setVideo(payload.getVideo());
        vo.setLiked(likeStatusAssembler.isLiked(requester == null ? null : requester.getUserid(), payload.getId()));
        vo.setAuthorFollowed(false);
        return vo;
    }

    /**
     * 作者快照优先（Day35 P1）：命中缓存时零跨服务调用。
     *
     * <p>
     * 仅在旧载荷（上线前写入、无 author 字段）上回落 Feign —— 一次性代价，
     * 该 key 的 TTL 过期重写后就不再发生。不做写回，是为了守住 B1
     * 「命中路径不写缓存」，否则每次读都自我覆盖一次。
     * </p>
     */
    private AuthorBriefVO resolveAuthor(ContentCachePayload payload) {
        AuthorBriefVO snapshot = payload.getAuthor();
        if (snapshot != null) {
            return snapshot;
        }
        return authorAssembler.byIds(List.of(payload.getUserId())).get(payload.getUserId());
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
     * <p>
     * 发生在任何写之前 —— 失败要发生在最便宜的时刻：
     * 校验失败时库里一个字节都没动，连回滚都不用。
     * 1 次 IN 批量查 + 计数比对（反 N+1）；distinct 顺手把 [1,1,2] 收敛成 [1,2]，
     * 防 rel 表出现重复关联。bindTags 内部还会再校验一次（它同时服务编辑路径，
     * 校验不能省）—— 发布侧的预校验换来的是「不进入写路径就失败」。
     * </p>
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

    /**
     * 各用户的全部内容数（契约 4.3）。
     *
     * <p>
     * 口径与 {@link #statsByUserIds} <b>刻意不同</b>（那个只数已发布），
     * 理由见接口上的注释：后台要看到全部才能判断谁在刷量。
     * </p>
     *
     * <p>
     * 空入参短路与 {@code statsByUserIds} 同一个理由：
     * {@code IN ()} 是 SQL 语法错误，而「查 0 个人」是正常输入。
     * </p>
     */
    @Override
    public List<ContentCountRow> countAllByUserIds(List<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyList();
        }
        return baseMapper.countAllByUserIds(userIds);
    }

    // ---------- 点赞计数（Day21，ADR-018 决策 B） ----------

    @Override
    public int addLikeCount(Long id, int delta) {
        if (baseMapper.addLikeCount(id, delta) == 0) {
            throw classifyZeroAffected(id);
        }
        // 计数变了必须失效（A10/E1）；只发事件，时机与分级收在监听器
        publishInvalidation(id, CacheChangeType.LIKE_COUNT);
        return readCountOrZero(id);
    }

    @Override
    public ContentLikeOutcomeVO likeOnce(Long id) {
        ContentLikeOutcomeVO outcome = new ContentLikeOutcomeVO();
        outcome.setLikeCount(addLikeCount(id, 1));
        // 作者取不到（内容刚被删）就留 null：调用方跳过通知，不猜
        outcome.setAuthorId(findAuthorId(id));
        return outcome;
    }

    /**
     * 影响 0 行的两种成因回读一次区分：不存在 2001，存在但非已发布 2002。
     * 门禁本身在 SQL 里，这里只把「为什么 0 行」翻译成前端能提示的码。
     */
    private BusinessException classifyZeroAffected(Long id) {
        return getById(id) == null
                ? new BusinessException(ErrorCode.CONTENT_NOT_FOUND)
                : new BusinessException(ErrorCode.CONTENT_FORBIDDEN);
    }

    @Override
    public int subLikeCount(Long id) {
        int affected = baseMapper.subLikeCountWherePositive(id);
        requireTouched(id, affected);
        publishIfChanged(id, affected);
        return readCountOrZero(id);
    }

    /** 影响 0 行有两种可能：内容不存在（404），或计数已经是 0（成功返回 0）—— 必须回读才能区分 */
    private void requireTouched(Long id, int affected) {
        if (affected == 0 && !exists(id)) {
            throw new BusinessException(ErrorCode.CONTENT_NOT_FOUND);
        }
    }

    /** 计数没变（影响 0 行 = 本来就是 0）就不发事件：缓存里的值仍然是对的，白删一次只是无谓 miss */
    private void publishIfChanged(Long id, int affected) {
        if (affected > 0) {
            publishInvalidation(id, CacheChangeType.LIKE_COUNT);
        }
    }

    private void publishInvalidation(Long contentId, CacheChangeType changeType) {
        eventPublisher.publishEvent(new ContentChangedEvent(contentId, changeType));
    }

    @Override
    public int getLikeCount(Long id) {
        return readCountOrZero(id);
    }

    // ---------- Day33：异步点赞的只读入口 ----------

    @Override
    public LikeContextVO likeContext(Long id) {
        Content content = getById(id);
        if (content == null) {
            throw new BusinessException(ErrorCode.CONTENT_NOT_FOUND);
        }
        if (content.getStatus() == null || content.getStatus() != 1) {
            throw new BusinessException(ErrorCode.CONTENT_FORBIDDEN);
        }
        LikeContextVO ctx = new LikeContextVO();
        ctx.setLikeCount(liveLikeCount(id));
        ctx.setAuthorId(content.getUserId());
        return ctx;
    }

    /**
     * 只读当前计数：Redis 非 cold 且有值就用它，否则回退 DB。
     *
     * <p>读路径不做任何重建、不发 Feign —— 一次点赞/详情读不该被 interaction-service 的延迟拖住。</p>
     */
    @Override
    public int liveLikeCount(Long id) {
        // 先判存在：内容已删时 Redis 可能还留着旧 field，但契约要求返回 0（与 getLikeCount 一致）
        Integer db = baseMapper.selectLikeCount(id);
        if (db == null) {
            return 0;
        }
        try {
            if (!counterService.isCold(id)) {
                Integer cached = counterService.countOf(id);
                if (cached != null) {
                    return cached;
                }
            }
        } catch (RuntimeException e) {
            log.debug("[like-counter] Redis 读取失败，回退 DB：contentId={} err={}", id, e.getMessage());
        }
        return db;
    }

    // ---------- Day33：评论计数同步写 ----------

    @Override
    public int addCommentCount(Long id, int delta) {
        int affected = baseMapper.addCommentCount(id, delta);
        if (affected > 0) {
            publishInvalidation(id, CacheChangeType.COMMENT_COUNT);
        }
        return readCommentCountOrZero(id);
    }

    @Override
    public int subCommentCount(Long id) {
        int affected = baseMapper.subCommentCountWherePositive(id);
        requireTouched(id, affected);
        if (affected > 0) {
            publishInvalidation(id, CacheChangeType.COMMENT_COUNT);
        }
        return readCommentCountOrZero(id);
    }

    private int readCommentCountOrZero(Long id) {
        Integer count = baseMapper.selectCommentCount(id);
        return count == null ? 0 : count;
    }

    @Override
    public boolean exists(Long id) {
        // 复用 selectLikeCount：它对不存在返回 null，正好就是「存在与否」的判据，
        // 不需要为了这个布尔再写一条 SELECT
        return baseMapper.selectLikeCount(id) != null;
    }

    /**
     * 内容作者 id；内容不存在返回 {@code null}。
     *
     * <p>
     * 刻意<b>不抛 CONTENT_NOT_FOUND</b>：调用方是「问一句作者是谁」的旁路查询，
     * 不是「打开内容详情」。抛异常会让调用方的 try-catch 把「内容不存在」
     * 与「content-service 挂了」压成同一个结果，而这两件事该走的路不同。
     * 返回 null 让调用方自己决定 —— 反正权限判定与通知发送都必须显式判 null。
     * </p>
     */
    @Override
    public Long findAuthorId(Long id) {
        return id == null ? null : baseMapper.selectAuthorId(id);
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

    /** 2001 在前：不存在就没资格谈可见性；只对 2001 回填空标记，2002 绝不回填 */
    private Content requireExistingOrCacheEmpty(Long contentId) {
        Content content = getById(contentId);
        if (content == null) {
            detailCache.putEmpty(contentId);
            throw new BusinessException(ErrorCode.CONTENT_NOT_FOUND);
        }
        return content;
    }

    /**
     * status=1 人人可见；否则仅作者本人/管理员（E12：判定只有一份，
     * DB 行与缓存载荷两个入口共用，命中路径的 2002 不会与回源漂移）。
     */
    private void requireVisible(Content content, UserContext requester) {
        requireVisible(content.getStatus() == null ? null : content.getStatus().intValue(),
                content.getUserId(), requester);
    }

    private void requireVisible(ContentCachePayload payload, UserContext requester) {
        requireVisible(payload.getStatus(), payload.getUserId(), requester);
    }

    private void requireVisible(Integer status, Long authorId, UserContext requester) {
        if (status != null && status == 1) {
            return;
        }
        boolean authorOrAdmin = requester != null
                && (Objects.equals(requester.getUserid(), authorId)
                        || (requester.getRoles() != null && requester.getRoles().contains(AuthHeaders.ROLE_ADMIN)));
        if (!authorOrAdmin) {
            throw new BusinessException(ErrorCode.CONTENT_FORBIDDEN);
        }
    }

    private ContentDetailVO toDetail(Content content, UserContext requester) {
        ContentDetailVO vo = new ContentDetailVO();
        ContentBriefRow row = toRow(content);
        Map<Long, AuthorBriefVO> authors = authorAssembler.byIds(List.of(row.getUserId()));
        Map<Long, List<TagBriefVO>> tags = contentTagRelService.mapTagsByContentIds(List.of(content.getId()));
        fillBrief(vo, row, authors, tags);
        fillDetailExtras(vo, content, requester);
        return vo;
    }

    /**
     * 详情专属字段。{@code liked} 从「写死 false」改成真查 interaction-service，
     * {@code authorFollowed} 仍是显式降级位（follow 表还没建，决策③：本次不动它）。
     */
    private void fillDetailExtras(ContentDetailVO vo, Content content, UserContext requester) {
        vo.setContentText(content.getContentText());
        vo.setVideo(videoOf(content));
        vo.setLiked(likeStatusAssembler.isLiked(requester == null ? null : requester.getUserid(), content.getId()));
        vo.setAuthorFollowed(false);
        vo.setViewCount(viewCountService.incrementAndGet(content.getId(), content.getViewCount()));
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
}
