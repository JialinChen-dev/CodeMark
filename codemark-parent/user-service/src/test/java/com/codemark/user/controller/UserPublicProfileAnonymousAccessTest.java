package com.codemark.user.controller;

import com.codemark.common.feign.ContentFeignClient;
import com.codemark.user.service.SysUserService;
import com.codemark.user.vo.UserPublicVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 契约 1.6 的「匿名可见」测试 —— 唯一一条把鉴权链路真正跑起来的测试。
 *
 * <p><b>为什么要单独开这个类</b>：其余 user-service 测试跑在
 * {@code application-test.yml} 里，那里 {@code codemark.web.interceptor.enabled=true}，
 * 拦截器是关掉的。也就是说那些 200 只能证明 Controller 本身没问题，
 * 证明不了「不登录也能访问」—— 而这正是 1.6 最核心的契约。
 * 本类用 {@link TestPropertySource} 单独把拦截器打开（独立应用上下文，不影响其他测试）。</p>
 *
 * <p><b>为什么必须成对写两条</b>：只写「匿名访问主页 200」是不够的 ——
 * 万一拦截器压根没生效，这条照样是绿的（主页 Controller 自己不查身份），
 * 于是「匿名可见」被证明的同时，整个服务的鉴权可能是裸的。
 * 所以第二条死盯一个私有路径必须 401。</p>
 *
 * <p><b>第二条为什么挑 {@code /api/user/{userId}/nickname} 而不是 {@code /api/user/me}</b>：
 * me 的 Controller 自己也判 {@code UserContextHolder.getUserId() == null} 然后抛未登录，
 * 于是「拦截器在不在」都返回 401 —— 那条断言测不出拦截器。
 * nickname 的 handler 完全不碰身份，401 只可能来自拦截器，它才是真检测器。
 * （已用变异验证：把 interceptor.enabled 改回 false，第一条仍绿、第二条变红（拿到 200）。
 * 顺带说明为什么是 200 不是 500 —— 早期这条路径会因为 @PathVariable 省略名字而 500，
 * 那次报错牵出了全项目的 -parameters 缺失，已在父 pom 修掉。）</p>
 *
 * <p>覆盖链路：@ComponentScan → WebConfig → UserContextInterceptor →
 * PublicPaths → Controller。这条链上任一环断掉，这里就会红。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "codemark.web.interceptor.enabled=true")
class UserPublicProfileAnonymousAccessTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private SysUserService sysUserService;

    @MockBean
    private ContentFeignClient contentFeignClient;

    @Test
    @DisplayName("不登录也能看公开主页：公开路径 + 无身份头 → 200")
    void anonymousCanSeePublicProfile() throws Exception {
        UserPublicVO profile = new UserPublicVO();
        profile.setId(1001L);
        profile.setNickname("阿七");
        profile.setAvatar("http://a/7.png");
        profile.setBio("后端一枚");
        profile.setContentCount(2);
        profile.setLikeCount(5);
        when(sysUserService.getPublicProfile(anyLong())).thenReturn(profile);

        // 不带任何身份头
        mockMvc.perform(get("/api/user/users/1001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value("阿七"));
    }

    @Test
    @DisplayName("拦截器真的在拦：私有路径无身份头 → 401")
    void privatePathStillRequiresLogin() throws Exception {
        // 这个 handler 自己不查身份，401 只可能是拦截器给的。
        // 换成 /api/user/me 就白测了 —— 它自己也会抛未登录，拦截器在与不在都是 401。
        mockMvc.perform(get("/api/user/1001/nickname"))
                .andExpect(status().isUnauthorized());
    }
}
