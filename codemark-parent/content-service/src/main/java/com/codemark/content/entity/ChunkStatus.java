package com.codemark.content.entity;

/**
 * 分片上传任务的状态机（api.md 2.9.2）。
 *
 * <h3>为什么必须是一个枚举</h3>
 * <p>状态流转是 {@code UPDATE ... WHERE upload_id = ? AND status = ?} 的 CAS，
 * {@code status} 会和 SQL 字面量打交道。让它散成魔法数字，等于把「MERGING 是几」
 * 这个知识复制三份（插入、CAS、判定），改一处漏一处就是静默错状态。</p>
 *
 * <h3>MERGING 能不能回退到 UPLOADING</h3>
 * <p>只有一种情况会回退：<b>合并前的完整性校验没过</b>（缺片 / 序号不连续）。
 * 缺片是可以补的，不回退的话用户补完那一片再 merge 会被 CAS 挡成 2011 ——
 * 接口刚说「少了第 N 片」，转头又不让人补，等于把人锁死。</p>
 *
 * <p>而<b>写入之后字节数不符</b>不回退：那种情况文件本身已经不可信
 * （分片被截断、声明大小与真实内容对不上），继续补片没有意义，应该重新 init。
 * 区分标准就一句话：<b>还没动过输出文件的失败可以重试，动过了就不可以。</b></p>
 */
public enum ChunkStatus {

    /** 初始化完成，正在收分片 */
    UPLOADING(0),
    /** 已被某个请求抢到、正在合并；此状态下拒绝新分片与重复合并 */
    MERGING(1),
    /** 已合并完成，url 已落库；再次 merge 走幂等分支 */
    MERGED(2);

    private final int code;

    ChunkStatus(int code) {
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
