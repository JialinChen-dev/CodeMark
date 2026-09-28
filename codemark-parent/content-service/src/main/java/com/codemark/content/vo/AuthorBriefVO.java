package com.codemark.content.vo;

import com.codemark.common.feign.UserBriefVO;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 内容对象内联的作者（契约 api.md 2.1 的 {@code AuthorBrief}）。
 *
 * <p>user_db 与 content_db 分库，JOIN 不可行 —— 这是拆库的代价，
 * 用服务间调用偿还（{@link com.codemark.content.service.AuthorAssembler}）。</p>
 */
@Data
@Schema(name = "AuthorBriefVO", description = "内容作者简要信息")
public class AuthorBriefVO {

    /** user-service 不可用（或用户已注销）时的占位昵称 —— 只损失 author 字段，不损失主接口 */
    public static final String UNKNOWN_NICKNAME = "已注销用户";

    @Schema(description = "用户ID（Long → JSON 字符串）")
    private Long id;

    @Schema(description = "昵称")
    private String nickname;

    @Schema(description = "头像地址")
    private String avatar;

    public static AuthorBriefVO from(UserBriefVO user) {
        AuthorBriefVO vo = new AuthorBriefVO();
        vo.setId(user.getId());
        vo.setNickname(user.getNickname());
        vo.setAvatar(user.getAvatar());
        return vo;
    }

    /** 降级占位：昵称固定文案，avatar 保持 null —— 显式的假值好过隐式的 null */
    public static AuthorBriefVO unknown(Long userId) {
        AuthorBriefVO vo = new AuthorBriefVO();
        vo.setId(userId);
        vo.setNickname(UNKNOWN_NICKNAME);
        return vo;
    }
}
