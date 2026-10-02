package com.codemark.content.util;

import java.text.Normalizer;

/**
 * 标签名的规范化规则：把「看起来不同、其实是同一个标签」的输入收敛成唯一形态。
 *
 * <h3>为什么必须有这个</h3>
 * {@code " Java "}、{@code "Ｊava"}（全角 J）、{@code "Java  Spring"}（中间两空格）
 * 在用户眼里都是同一个标签，但对数据库来说是完全不同的三个字符串。
 * 不收敛的话，标签表会迅速膨胀出同义词，且事后极难归并 —— 你无法判断文章该归到哪个 ID。
 */
public final class TagNames {

    private TagNames() {
    }

    /**
     * @param raw 用户原始输入，可以是 null（null 时返回 null，交由 {@code @NotBlank} 拦截）
     * @return 规范化后的标签名
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        return Normalizer.normalize(raw, Normalizer.Form.NFKC)
                         .trim()
                         .replaceAll("\\s+", " ");
    }
}
