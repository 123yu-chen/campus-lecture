package com.wang.lecture.controller;

import com.wang.lecture.common.Result;
import com.wang.lecture.service.AdminAuthService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth/admin")
public class AdminAuthController {

    private final AdminAuthService adminAuthService;

    public AdminAuthController(AdminAuthService adminAuthService) {
        this.adminAuthService = adminAuthService;
    }

    @PostMapping("/login")
    public Result<Map<String, String>> login(@RequestBody Map<String, String> body) {
        String username = body == null ? null : body.get("username");
        String password = body == null ? null : body.get("password");
        return adminAuthService.login(username, password);
    }

    @GetMapping("/me")
    public Result<Map<String, String>> me(@RequestHeader(value = "X-Admin-Token", required = false) String token) {
        if (!adminAuthService.isValidToken(token)) {
            return Result.fail("未登录管理员账号");
        }
        return Result.ok(Map.of("displayName", adminAuthService.getDisplayName(token)));
    }

    @PostMapping("/logout")
    public Result<String> logout(@RequestHeader(value = "X-Admin-Token", required = false) String token) {
        adminAuthService.logout(token);
        return Result.ok("已退出管理员登录");
    }
}
