package com.wang.lecture.controller;

import com.wang.lecture.common.Result;
import com.wang.lecture.entity.Activity;
import com.wang.lecture.service.ActivityService;
import com.wang.lecture.service.AdminAuthService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/activity")
public class ActivityController {

    private final ActivityService activityService;
    private final AdminAuthService adminAuthService;

    public ActivityController(ActivityService activityService, AdminAuthService adminAuthService) {
        this.activityService = activityService;
        this.adminAuthService = adminAuthService;
    }

    /** 学生端大厅：仅返回报名中(1)与进行中/已开始(2)的讲座 */
    @GetMapping("/list")
    public Result<List<Activity>> list() {
        return Result.ok(activityService.listForStudents());
    }

    /** 管理员端列表：返回全部状态的讲座，支持按 status 筛选 */
    @GetMapping("/manage/list")
    public Result<List<Activity>> manageList(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestParam(required = false) Integer status) {
        if (!adminAuthService.isValidToken(token)) {
            return Result.fail("无权限：请先登录管理员账号");
        }
        return Result.ok(activityService.listAllForAdmin(status));
    }

    @PostMapping
    public Result<Activity> create(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestBody Activity activity) {
        if (!adminAuthService.isValidToken(token)) {
            return Result.fail("无权限：请先登录管理员账号");
        }
        return activityService.create(activity);
    }

    @PostMapping("/{id}/start")
    public Result<String> start(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable Long id) {
        if (!adminAuthService.isValidToken(token)) {
            return Result.fail("无权限：请先登录管理员账号");
        }
        return activityService.startActivity(id);
    }

    @PostMapping("/{id}/finish")
    public Result<String> finish(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable Long id) {
        if (!adminAuthService.isValidToken(token)) {
            return Result.fail("无权限：请先登录管理员账号");
        }
        return activityService.finishActivity(id);
    }

    @PostMapping("/{id}/cancel")
    public Result<String> cancel(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable Long id) {
        if (!adminAuthService.isValidToken(token)) {
            return Result.fail("无权限：请先登录管理员账号");
        }
        return activityService.cancelActivity(id);
    }

    @PostMapping("/{id}/checkin-code")
    public Result<Map<String, Object>> generateCheckinCode(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable Long id,
            @RequestParam(required = false, defaultValue = "10") Integer validMinutes) {
        if (!adminAuthService.isValidToken(token)) {
            return Result.fail("无权限：仅管理员可生成现场动态签到码");
        }
        return activityService.generateCheckinCode(id, validMinutes);
    }

    @GetMapping("/{id}/roster")
    public Result<List<Map<String, Object>>> roster(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable Long id) {
        if (!adminAuthService.isValidToken(token)) {
            return Result.fail("无权限：仅管理员可查看报名签到名单");
        }
        return activityService.getRoster(id);
    }

    @GetMapping("/{id}/roster/export")
    public ResponseEntity<byte[]> exportRoster(
            @RequestHeader(value = "X-Admin-Token", required = false) String headerToken,
            @RequestParam(value = "token", required = false) String queryToken,
            @PathVariable Long id) {
        String token = (headerToken != null && !headerToken.isBlank()) ? headerToken : queryToken;
        if (!adminAuthService.isValidToken(token)) {
            return ResponseEntity.status(403)
                    .contentType(MediaType.TEXT_PLAIN)
                    .body("无权限：请先登录管理员账号".getBytes(StandardCharsets.UTF_8));
        }
        byte[] csvBytes = activityService.buildRosterCsv(id).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"lecture_" + id + "_roster.csv\"")
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(csvBytes);
    }
}
