package com.wang.lecture.controller;

import com.wang.lecture.common.Result;
import com.wang.lecture.service.StudentAuthService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth/student")
public class StudentAuthController {

    private final StudentAuthService studentAuthService;

    public StudentAuthController(StudentAuthService studentAuthService) {
        this.studentAuthService = studentAuthService;
    }

    @PostMapping("/register")
    public Result<Map<String, Object>> register(@RequestBody Map<String, String> body) {
        if (body == null) {
            return Result.fail("注册信息不能为空");
        }
        return studentAuthService.register(
                body.get("studentNo"),
                body.get("name"),
                body.get("college"),
                body.get("majorClass"),
                body.get("password"));
    }

    @PostMapping("/login")
    public Result<Map<String, Object>> login(@RequestBody Map<String, String> body) {
        String studentNo = body == null ? null : body.get("studentNo");
        String password = body == null ? null : body.get("password");
        return studentAuthService.login(studentNo, password);
    }

    @GetMapping("/me")
    public Result<Map<String, Object>> me(
            @RequestHeader(value = "X-Student-Token", required = false) String token) {
        return studentAuthService.me(token);
    }

    @PostMapping("/logout")
    public Result<String> logout(
            @RequestHeader(value = "X-Student-Token", required = false) String token) {
        studentAuthService.logout(token);
        return Result.ok("已退出学生账号");
    }
}
