package com.wang.lecture.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wang.lecture.common.Result;
import com.wang.lecture.entity.Activity;
import com.wang.lecture.entity.Reservation;
import com.wang.lecture.entity.Waitlist;
import com.wang.lecture.mapper.ActivityMapper;
import com.wang.lecture.mapper.ReservationMapper;
import com.wang.lecture.mapper.WaitlistMapper;
import com.wang.lecture.service.ActivityService;
import com.wang.lecture.service.AdminAuthService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/stats")
public class StatsController {

    private final ActivityMapper activityMapper;
    private final ReservationMapper reservationMapper;
    private final WaitlistMapper waitlistMapper;
    private final AdminAuthService adminAuthService;
    private final ActivityService activityService;

    public StatsController(ActivityMapper activityMapper,
                           ReservationMapper reservationMapper,
                           WaitlistMapper waitlistMapper,
                           AdminAuthService adminAuthService,
                           ActivityService activityService) {
        this.activityMapper = activityMapper;
        this.reservationMapper = reservationMapper;
        this.waitlistMapper = waitlistMapper;
        this.adminAuthService = adminAuthService;
        this.activityService = activityService;
    }

    @GetMapping
    public Result<List<Map<String, Object>>> overview(
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        if (!adminAuthService.isValidToken(token)) {
            return Result.fail("无权限：请先登录管理员账号查看数据看板");
        }
        activityService.syncTimeBasedStatuses();
        List<Activity> activities = activityMapper.selectList(new QueryWrapper<Activity>().orderByAsc("id"));
        List<Map<String, Object>> result = new ArrayList<>();

        for (Activity activity : activities) {
            Long id = activity.getId();
            long activeBooked = reservationMapper.selectCount(
                    new QueryWrapper<Reservation>().eq("activity_id", id).in("status", 1, 2));
            long checkedIn = reservationMapper.selectCount(
                    new QueryWrapper<Reservation>().eq("activity_id", id).eq("status", 2));
            long waitlistPending = waitlistMapper.selectCount(
                    new QueryWrapper<Waitlist>().eq("activity_id", id).eq("status", 0));
            long waitlistPromoted = waitlistMapper.selectCount(
                    new QueryWrapper<Waitlist>().eq("activity_id", id).eq("status", 1));

            double bookingRate = activity.getTotalQuota() > 0
                    ? Math.round(activeBooked * 1000.0 / activity.getTotalQuota()) / 10.0 : 0.0;
            double attendanceRate = activeBooked > 0
                    ? Math.round(checkedIn * 1000.0 / activeBooked) / 10.0 : 0.0;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("activityId", id);
            row.put("title", activity.getTitle());
            row.put("status", activity.getStatus());
            row.put("durationMinutes", activity.getDurationMinutes());
            row.put("totalQuota", activity.getTotalQuota());
            row.put("remainingQuota", activity.getRemainingQuota());
            row.put("activeBooked", activeBooked);
            row.put("checkedIn", checkedIn);
            row.put("waitlistPending", waitlistPending);
            row.put("waitlistPromoted", waitlistPromoted);
            row.put("bookingRate", bookingRate);
            row.put("attendanceRate", attendanceRate);
            result.add(row);
        }

        return Result.ok(result);
    }
}
