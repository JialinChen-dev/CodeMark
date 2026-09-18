package com.codemark.content.controller;

import com.codemark.common.feign.UserFeignClient;
import com.codemark.common.result.Result;
import jakarta.annotation.Resource;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内容主表 前端控制器
 *
 * @author codemark
 * @since 2026-09-10
 */
@RestController
@RequestMapping("/content")
public class ContentController {

    @Resource
    private UserFeignClient userFeignClient;

    @GetMapping("/test/{user_id}")
    public Result<String> testUser(@PathVariable("user_id") Long user_id){
        return userFeignClient.getNickName(user_id);
    }

}
