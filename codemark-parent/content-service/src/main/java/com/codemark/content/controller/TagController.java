package com.codemark.content.controller;

import com.codemark.common.result.Result;
import com.codemark.content.dto.TagCreateDTO;
import com.codemark.content.dto.TagUpdateDTO;
import com.codemark.content.service.TagService;
import com.codemark.content.vo.TagBriefVO;
import com.codemark.content.vo.TagVO;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 标签接口。对应 api.md 2.8（列表）与 2.12（增删改）。
 *
 * <p>路径遵循 api.md 0.2：{@code /api/{服务标识}/{资源}/{可选标识}}，三段起。
 * 网关按 {@code /api/content/**} 路由，写成短前缀会导致网关能转发、服务内无映射 → 404。</p>
 *
 * <p>类上的 Swagger 注解用的是全限定名 —— {@code io.swagger.v3.oas.annotations.tags.Tag}
 * 和 {@code com.codemark.content.entity.Tag} 同名，两边都 import 会编译冲突。</p>
 */
@io.swagger.v3.oas.annotations.tags.Tag(name = "标签管理", description = "标签的增删改查")
@RestController
@RequestMapping("/api/content/tags")
public class TagController {

    private final TagService tagService;

    public TagController(TagService tagService) {
        this.tagService = tagService;
    }

    @Operation(summary = "新建标签", description = "标签名唯一，同名返回 2003")
    @PostMapping
    public Result<TagBriefVO> create(@Valid @RequestBody TagCreateDTO dto) {
        // TODO: 管理员校验（api.md 2.12 要求非管理员返回 403），随 Day24 的 RBAC 一起补
        return Result.success(tagService.createTag(dto));
    }

    @Operation(summary = "修改标签", description = "改名或改排序；改名后与他人重名返回 2003")
    @PutMapping("/{tagId}")
    public Result<TagBriefVO> update(@PathVariable Long tagId,
                                     @Valid @RequestBody TagUpdateDTO dto) {
        // TODO: 管理员校验，同上
        return Result.success(tagService.updateTag(tagId, dto));
    }

    @Operation(summary = "删除标签", description = "标签下仍有内容时拒绝删除，返回 2004")
    @DeleteMapping("/{tagId}")
    public Result<Void> delete(@PathVariable Long tagId) {
        // TODO: 管理员校验，同上
        tagService.deleteTag(tagId);
        return Result.success();
    }

    @Operation(summary = "标签列表", description = "含已发布内容数，按 sort 升序；无需登录")
    @GetMapping
    public Result<List<TagVO>> list() {
        return Result.success(tagService.listTags());
    }
}
