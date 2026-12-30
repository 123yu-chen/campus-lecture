package com.wang.lecture.controller;

import com.wang.lecture.common.Result;
import com.wang.lecture.entity.Reservation;
import com.wang.lecture.entity.Waitlist;
import com.wang.lecture.service.AdminAuthService;
import com.wang.lecture.service.ReservationService;
import com.wang.lecture.service.StudentAuthService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reservation")
public class ReservationController {

    private final ReservationService reservationService;
    private final AdminAuthService adminAuthService;
    private final StudentAuthService studentAuthService;

    public ReservationController(ReservationService reservationService,
                                 AdminAuthService adminAuthService,
                                 StudentAuthService studentAuthService) {
        this.reservationService = reservationService;
        this.adminAuthService = adminAuthService;
        this.studentAuthService = studentAuthService;
    }

    @PostMapping("/book")
    public Result<Reservation> book(
            @RequestHeader(value = "X-Student-Token", required = false) String token,
            @RequestParam Long activityId) {
        String studentNo = studentAuthService.getStudentNoByToken(token);
        if (studentNo == null) {
            return Result.fail("请先登录学生账号后再预约");
        }
        return reservationService.book(activityId, studentNo);
    }

    @GetMapping("/my")
    public Result<List<Map<String, Object>>> my(
            @RequestHeader(value = "X-Student-Token", required = false) String token) {
        String studentNo = studentAuthService.getStudentNoByToken(token);
        if (studentNo == null) {
            return Result.fail("请先登录学生账号");
        }
        return Result.ok(reservationService.listByStudent(studentNo));
    }

    @GetMapping("/my-waitlist")
    public Result<List<Map<String, Object>>> myWaitlist(
            @RequestHeader(value = "X-Student-Token", required = false) String token) {
        String studentNo = studentAuthService.getStudentNoByToken(token);
        if (studentNo == null) {
            return Result.fail("请先登录学生账号");
        }
        return Result.ok(reservationService.listWaitlistByStudent(studentNo));
    }

    @PostMapping("/waitlist")
    public Result<Waitlist> waitlist(
            @RequestHeader(value = "X-Student-Token", required = false) String token,
            @RequestParam Long activityId) {
        String studentNo = studentAuthService.getStudentNoByToken(token);
        if (studentNo == null) {
            return Result.fail("请先登录学生账号后再加入候补");
        }
        return reservationService.joinWaitlist(activityId, studentNo);
    }

    @PostMapping("/waitlist/cancel")
    public Result<String> cancelWaitlist(
            @RequestHeader(value = "X-Student-Token", required = false) String token,
            @RequestParam Long activityId) {
        String studentNo = studentAuthService.getStudentNoByToken(token);
        if (studentNo == null) {
            return Result.fail("请先登录学生账号");
        }
        return reservationService.cancelWaitlist(activityId, studentNo);
    }

    @PostMapping("/cancel")
    public Result<String> cancel(
            @RequestHeader(value = "X-Student-Token", required = false) String token,
            @RequestParam Long activityId) {
        String studentNo = studentAuthService.getStudentNoByToken(token);
        if (studentNo == null) {
            return Result.fail("请先登录学生账号");
        }
        return reservationService.cancel(activityId, studentNo);
    }

    @PostMapping("/checkin")
    public Result<String> checkin(
            @RequestHeader(value = "X-Student-Token", required = false) String token,
            @RequestParam Long activityId,
            @RequestParam String checkinCode) {
        String studentNo = studentAuthService.getStudentNoByToken(token);
        if (studentNo == null) {
            return Result.fail("请先登录学生账号后再签到");
        }
        return reservationService.checkin(activityId, studentNo, checkinCode);
    }

    @PostMapping("/release-unchecked")
    public Result<String> releaseUnchecked(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestParam Long activityId) {
        if (!adminAuthService.isValidToken(token)) {
            return Result.fail("无权限：仅管理员可执行未签到名额释放");
        }
        return reservationService.releaseUnchecked(activityId);
    }
}