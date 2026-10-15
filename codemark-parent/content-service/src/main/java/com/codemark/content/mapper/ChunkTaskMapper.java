package com.codemark.content.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.codemark.content.entity.ChunkTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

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
     * <p>过期判断放在 SQL 里而不是查出来再比：少一次往返，也避免同一条任务
     * 在不同实例上得出不同结论。</p>
     *
     * <p><b>{@code now} 传应用时钟，不是数据库的 NOW()。</b>
     * 因为 {@code expire_at} 是用应用时钟算出来写进去的（见
     * {@code ChunkUploadServiceImpl.init}）—— 两边都用应用钟才对称。
     * 混用（写入用应用钟、判断用 DB 钟）会在两台机器时钟有偏差时
     * 把没到期的任务判成过期，或让过期任务迟迟不被判掉。</p>
     *
     * <p>为什么不改成 {@code DATE_ADD(NOW(), INTERVAL 24 HOUR)} 落库：
     * MySQL 5.6 不支持非常量列的 DEFAULT 表达式；而改成数据库算之后，
     * 响应里的 {@code expireAt} 又与库里存的值不同源，前端回显仍要多查一次。</p>
     */
    ChunkTask selectByUploadId(@Param("uploadId") String uploadId,
                                @Param("now") LocalDateTime now);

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
