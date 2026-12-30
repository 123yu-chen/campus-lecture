package com.wang.lecture.controller;

import com.wang.lecture.common.Result;
import com.wang.lecture.service.AdminAuthService;
import com.wang.lecture.service.StudentAuthService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/students")
public class StudentAdminController {

    private final AdminAuthService adminAuthService;
    private final StudentAuthService studentAuthService;

    public StudentAdminController(AdminAuthService adminAuthService,
                                  StudentAuthService studentAuthService) {
        this.adminAuthService = adminAuthService;
        this.studentAuthService = studentAuthService;
    }

    @GetMapping
    public Result<List<Map<String, Object>>> list(
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        if (!adminAuthService.isValidToken(token)) {
            return Result.fail("无权限：请先登录管理员账号");
        }
        return Result.ok(studentAuthService.listAllForAdmin());
    }

    @PostMapping("/{studentNo}/restore-credit")
    public Result<String> restoreCredit(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String studentNo) {
        if (!adminAuthService.isValidToken(token)) {
            return Result.fail("无权限：请先登录管理员账号");
        }
        return studentAuthService.restoreCredit(studentNo);
    }
}
