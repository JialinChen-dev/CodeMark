package com.codemark.content.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.codemark.content.entity.ChunkTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 分片上传任务表。SQL 在同包 XML 里。
 *
 * <h3>两个 update 为什么返回 int 且必须被检查</h3>
 * <p>{@code markMerging} / {@code markMerged} 是 <b>CAS</b>：SQL 里带
 * {@code AND status = ?}，返回的是<b>影响行数</b>。并发 merge 时只有一个请求
 * 能拿到 1，其余拿到 0 —— 拿到 0 就必须拒绝（2011），不能继续往下走。</p>
 *
 * <p>这是本项目「正确性在数据库层兜底」的落地方式：应用层不做并发正确性的
 * 担保人，只负责把数据库给出的裁决翻译成错误码。</p>
 */
@Mapper
public interface ChunkTaskMapper extends BaseMapper<ChunkTask> {

    /**
     * 按 uploadId 取任务；已过期的视为不存在（返回 null）。
     *
     * <p>过期判断放在 SQL 里而不是查出来再比：少一次往返，也避免「应用服务器
     * 时钟与数据库不一致」导致同一条任务在不同实例上结论不同。</p>
     */
    ChunkTask selectByUploadId(@Param("uploadId") String uploadId);

    /** UPLOADING → MERGING。返回 1 表示抢到，0 表示已被别人抢走或任务不在该状态 */
    int markMerging(@Param("uploadId") String uploadId);

    /** MERGING → MERGED 并回填 url。返回 1 表示本次是首个成功合并 */
    int markMerged(@Param("uploadId") String uploadId, @Param("url") String url);

    /**
     * MERGING → UPLOADING：合并前的完整性校验没过（缺片 / 序号不连续），把任务放回可继续状态。
     *
     * <p>缺片是可以补的。不放回的话，用户补完那一片再 merge 会被 CAS 挡成 2011 ——
     * 接口刚告诉他「少了第 N 片」，转头又不让他补，等于把人锁死。</p>
     */
    int markReopen(@Param("uploadId") String uploadId);
}
