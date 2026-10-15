package com.codemark.content.service;

import com.codemark.content.vo.ContentReviewVO;

/**
 * 内容审核服务（Day24，契约 4.2）。
 *
 * <p>实现见 {@code ContentReviewServiceImpl}。这里只有接口是为了
 * 「Service 可以被 mock 掉测 Controller」—— 但注意 {@code @MockBean} 只能 mock
 * 协作对象，mock 被测组件会连带屏蔽装配期问题。</p>
 */
public interface ContentReviewService {

    /**
     * 审核内容。
     *
     * @param contentId  内容 id
     * @param toStatus   目标状态：1 通过 / 2 下架。<b>不允许 0</b>
     * @param reason     驳回原因，下架时必填（trim 后非空且 ≤255）
     * @param operatorId 操作人 id，<b>只能来自可信头</b>
     * @return 变更后的 id 与 status
     *
     * @implSpec ⚠️ 返回 {@link ContentReviewVO} 而不是 {@code Content} 实体。
     * 初版返回实体、只填 id 与 status，那是「一个声称自己是完整内容、
     * 实际只有 2/13 字段有值」的对象：后来人写 {@code result.getTitle()}
     * 编译通过运行给 null；哪天有人改成直接返回 selectById 读到的实体，
     * 响应里会多出 contentText / viewCount / likeCount 而没有任何测试会红。
     * 返回类型只装得下契约允许的字段，第三种可能就被编译器拦住了。
     */
    ContentReviewVO review(Long contentId, Byte toStatus, String reason, Long operatorId);
}
