package com.codemark.content.controller;

import com.codemark.common.result.Result;
import com.codemark.content.service.ContentTagRelService;
import com.codemark.content.vo.TagBriefVO;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 内容-标签关联接口。对应 api.md 2.11。
 */
@io.swagger.v3.oas.annotations.tags.Tag(name = "内容标签关联", description = "内容与标签的绑定查询")
@RestController
@RequestMapping("/api/content/contents")
public class ContentTagRelController {

    private final ContentTagRelService contentTagRelService;

    public ContentTagRelController(ContentTagRelService contentTagRelService) {
        this.contentTagRelService = contentTagRelService;
    }

    @Operation(summary = "查询某条内容上的标签", description = "供内容编辑页单独使用；详情页通常已从详情接口拿到 tags")
    @GetMapping("/{contentId}/tags")
    public Result<List<TagBriefVO>> tagsOfContent(@PathVariable Long contentId) {
        return Result.success(contentTagRelService.listTagsOfContent(contentId));
    }
}
