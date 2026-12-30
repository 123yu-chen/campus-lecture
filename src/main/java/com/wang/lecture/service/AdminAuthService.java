package com.wang.lecture.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wang.lecture.common.PasswordUtil;
import com.wang.lecture.common.Result;
import com.wang.lecture.entity.AdminUser;
import com.wang.lecture.mapper.AdminUserMapper;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

@Service
public class AdminAuthService {

    private final AdminUserMapper adminUserMapper;
    private final Map<String, String> tokenStore = new ConcurrentHashMap<>();

    public AdminAuthService(AdminUserMapper adminUserMapper) {
        this.adminUserMapper = adminUserMapper;
    }

    public Result<Map<String, String>> login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            return Result.fail("账号和密码不能为空");
        }
        QueryWrapper<AdminUser> query = new QueryWrapper<>();
        query.eq("username", username.trim());
        AdminUser admin = adminUserMapper.selectOne(query);
        if (admin == null || !PasswordUtil.matches(password, admin.getPassword())) {
            return Result.fail("管理员账号或密码错误");
        }

        String token = UUID.randomUUID().toString().replace("-", "");
        tokenStore.put(token, admin.getDisplayName());
        return Result.ok(Map.of(
                "token", token,
                "username", admin.getUsername(),
                "displayName", admin.getDisplayName()
        ));
    }

    public boolean isValidToken(String token) {
        return token != null && !token.isBlank() && tokenStore.containsKey(token);
    }

    public String getDisplayName(String token) {
        if (token == null) {
            return null;
        }
        return tokenStore.get(token);
    }

    public void logout(String token) {
        if (token != null) {
            tokenStore.remove(token);
        }
    }
}
