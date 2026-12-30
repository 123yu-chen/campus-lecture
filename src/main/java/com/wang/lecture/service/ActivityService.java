package com.wang.lecture.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.wang.lecture.common.Result;
import com.wang.lecture.entity.Activity;
import com.wang.lecture.entity.Reservation;
import com.wang.lecture.entity.Student;
import com.wang.lecture.entity.Waitlist;
import com.wang.lecture.mapper.ActivityMapper;
import com.wang.lecture.mapper.ReservationMapper;
import com.wang.lecture.mapper.StudentMapper;
import com.wang.lecture.mapper.WaitlistMapper;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ActivityService {

    private static final SecureRandom CODE_RANDOM = new SecureRandom();
    private static final DateTimeFormatter DT_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ActivityMapper activityMapper;
    private final ReservationMapper reservationMapper;
    private final WaitlistMapper waitlistMapper;
    private final StudentMapper studentMapper;

    public ActivityService(ActivityMapper activityMapper,
                           ReservationMapper reservationMapper,
                           WaitlistMapper waitlistMapper,
                           StudentMapper studentMapper) {
        this.activityMapper = activityMapper;
        this.reservationMapper = reservationMapper;
        this.waitlistMapper = waitlistMapper;
        this.studentMapper = studentMapper;
    }

    public List<Activity> listForStudents() {
        syncTimeBasedStatuses();
        // 学生端大厅只展示“1报名中”和“2进行中(已开始)”的讲座，隐藏已结束(3)与已取消(4)
        QueryWrapper<Activity> query = new QueryWrapper<>();
        query.in("status", 1, 2).orderByAsc("id");
        List<Activity> list = activityMapper.selectList(query);
        // 安全脱敏：学生端绝不下发动态签到码，防止 F12 抓包绕过现场签到
        for (Activity a : list) {
            a.setCheckinCode(null);
            a.setCheckinCodeExpireAt(null);
        }
        return list;
    }

    public List<Activity> listAllForAdmin(Integer status) {
        syncTimeBasedStatuses();
        QueryWrapper<Activity> query = new QueryWrapper<>();
        if (status != null) {
            query.eq("status", status);
        }
        query.orderByAsc("id");
        return activityMapper.selectList(query);
    }

    public void syncTimeBasedStatuses() {
        LocalDateTime now = LocalDateTime.now();
        // 1. 超过结束时间且仍在报名中(1)或进行中(2) -> 自动变为 3(已结束)
        UpdateWrapper<Activity> toFinished = new UpdateWrapper<>();
        toFinished.in("status", 1, 2)
                .le("end_time", now)
                .set("status", 3);
        activityMapper.update(null, toFinished);

        // 2. 已到开讲时间且尚未结束，且仍在报名中(1) -> 自动变为 2(进行中/已开始)
        UpdateWrapper<Activity> toOngoing = new UpdateWrapper<>();
        toOngoing.eq("status", 1)
                .le("start_time", now)
                .gt("end_time", now)
                .set("status", 2);
        activityMapper.update(null, toOngoing);
    }

    public Result<Activity> create(Activity activity) {
        if (activity.getTitle() == null || activity.getTitle().isBlank()) {
            return Result.fail("讲座标题不能为空");
        }
        if (activity.getSpeaker() == null || activity.getSpeaker().isBlank()) {
            return Result.fail("主讲人不能为空");
        }
        if (activity.getLocation() == null || activity.getLocation().isBlank()) {
            return Result.fail("举办地点不能为空");
        }
        if (activity.getTotalQuota() == null || activity.getTotalQuota() <= 0) {
            return Result.fail("总名额必须大于 0");
        }

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime startTime = activity.getStartTime() != null ? activity.getStartTime() : now.plusDays(3);
        Integer durationMinutes = activity.getDurationMinutes();
        LocalDateTime endTime = activity.getEndTime();

        if (endTime != null) {
            if (!endTime.isAfter(startTime)) {
                return Result.fail("讲座结束时间必须晚于开始时间");
            }
            durationMinutes = (int) Duration.between(startTime, endTime).toMinutes();
        } else {
            if (durationMinutes == null || durationMinutes <= 0) {
                durationMinutes = 90;
            }
            endTime = startTime.plusMinutes(durationMinutes);
        }

        activity.setId(null);
        activity.setRemainingQuota(activity.getTotalQuota());
        activity.setStatus(1);
        activity.setVersion(0);
        activity.setStartTime(startTime);
        activity.setEndTime(endTime);
        activity.setDurationMinutes(durationMinutes);
        if (activity.getRegisterStart() == null) {
            activity.setRegisterStart(now);
        }
        if (activity.getRegisterEnd() == null) {
            activity.setRegisterEnd(startTime.minusHours(1));
        }

        activityMapper.insert(activity);
        return Result.ok(activity);
    }

    @Transactional(rollbackFor = Exception.class)
    public Result<String> startActivity(Long activityId) {
        Activity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        if (activity.getStatus() == 2) {
            return Result.fail("该讲座已经处于进行中（已开始）状态");
        }
        if (activity.getStatus() != 1) {
            return Result.fail("只有「报名中」的讲座才能切换为「已开始」");
        }
        activity.setStatus(2);
        activityMapper.updateById(activity);
        return Result.ok("讲座《" + activity.getTitle() + "》已切换为「进行中（已开始）」，报名通道已关闭，现场签到仍开放");
    }

    @Transactional(rollbackFor = Exception.class)
    public Result<String> finishActivity(Long activityId) {
        Activity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        if (activity.getStatus() == 3) {
            return Result.fail("该讲座已经结束");
        }
        if (activity.getStatus() == 4) {
            return Result.fail("已取消的讲座无法标记为已结束");
        }
        activity.setStatus(3);
        activityMapper.updateById(activity);
        return Result.ok("讲座《" + activity.getTitle() + "》已切换为「已结束」，已从学生大厅下线并归档");
    }

    @Transactional(rollbackFor = Exception.class)
    public Result<String> cancelActivity(Long activityId) {
        Activity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        if (activity.getStatus() == 4) {
            return Result.fail("该讲座已经是取消状态");
        }
        if (activity.getStatus() == 3) {
            return Result.fail("已结束的讲座不能再取消");
        }

        // 1. 将讲座状态标记为 4（已取消）
        activity.setStatus(4);
        activityMapper.updateById(activity);

        // 2. 级联取消该讲座所有“已预约(1)”记录
        UpdateWrapper<Reservation> resUpdate = new UpdateWrapper<>();
        resUpdate.eq("activity_id", activityId)
                .eq("status", 1)
                .set("status", 3);
        int cancelledReservations = reservationMapper.update(null, resUpdate);

        // 3. 级联取消该讲座所有“排队中(0)”候补记录
        UpdateWrapper<Waitlist> waitUpdate = new UpdateWrapper<>();
        waitUpdate.eq("activity_id", activityId)
                .eq("status", 0)
                .set("status", 2);
        int cancelledWaitlist = waitlistMapper.update(null, waitUpdate);

        return Result.ok("讲座《" + activity.getTitle() + "》已取消并从学生大厅隐藏，同步取消了 "
                + cancelledReservations + " 条预约和 " + cancelledWaitlist + " 条候补排队");
    }

    public Result<Map<String, Object>> generateCheckinCode(Long activityId, Integer validMinutes) {
        syncTimeBasedStatuses();
        Activity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        if (activity.getStatus() != 1 && activity.getStatus() != 2) {
            return Result.fail("仅「报名中」或「进行中」的讲座可开启现场动态签到码");
        }
        int minutes = (validMinutes == null || validMinutes < 1 || validMinutes > 120) ? 10 : validMinutes;
        String code = String.valueOf(100000 + CODE_RANDOM.nextInt(900000));
        LocalDateTime expireAt = LocalDateTime.now().plusMinutes(minutes);

        activity.setCheckinCode(code);
        activity.setCheckinCodeExpireAt(expireAt);
        activityMapper.updateById(activity);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("activityId", activity.getId());
        data.put("title", activity.getTitle());
        data.put("checkinCode", code);
        data.put("validMinutes", minutes);
        data.put("expireAt", expireAt);
        return Result.ok(data);
    }

    public Result<List<Map<String, Object>>> getRoster(Long activityId) {
        Activity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        List<Reservation> reservations = reservationMapper.selectList(
                new QueryWrapper<Reservation>().eq("activity_id", activityId).orderByAsc("id"));
        Map<String, Student> studentMap = loadStudentMap();

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Reservation r : reservations) {
            Student s = studentMap.get(r.getStudentNo());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("reservationId", r.getId());
            row.put("studentNo", r.getStudentNo());
            row.put("studentName", s != null ? s.getName() : "未知");
            row.put("college", s != null ? s.getCollege() : "-");
            row.put("majorClass", s != null ? s.getMajorClass() : "-");
            row.put("creditScore", s != null ? s.getCreditScore() : 100);
            row.put("status", r.getStatus());
            row.put("statusText", reservationStatusText(r.getStatus()));
            row.put("createdAt", r.getCreatedAt());
            row.put("updatedAt", r.getUpdatedAt());
            rows.add(row);
        }
        return Result.ok(rows);
    }

    public String buildRosterCsv(Long activityId) {
        Result<List<Map<String, Object>>> res = getRoster(activityId);
        StringBuilder sb = new StringBuilder("\uFEFF");
        sb.append("预约单ID,学号,姓名,学院,专业班级,信用分,状态,预约时间,更新时间\r\n");
        if (res.code() == 0 && res.data() != null) {
            for (Map<String, Object> row : res.data()) {
                sb.append(csvCell(row.get("reservationId"))).append(',')
                        .append(csvCell(row.get("studentNo"))).append(',')
                        .append(csvCell(row.get("studentName"))).append(',')
                        .append(csvCell(row.get("college"))).append(',')
                        .append(csvCell(row.get("majorClass"))).append(',')
                        .append(csvCell(row.get("creditScore"))).append(',')
                        .append(csvCell(row.get("statusText"))).append(',')
                        .append(csvCell(formatDt(row.get("createdAt")))).append(',')
                        .append(csvCell(formatDt(row.get("updatedAt")))).append("\r\n");
            }
        }
        return sb.toString();
    }

    private Map<String, Student> loadStudentMap() {
        List<Student> students = studentMapper.selectList(null);
        Map<String, Student> map = new HashMap<>();
        for (Student s : students) {
            map.put(s.getStudentNo(), s);
        }
        return map;
    }

    private String reservationStatusText(Integer status) {
        if (status == null) {
            return "-";
        }
        return switch (status) {
            case 1 -> "已预约(未签到)";
            case 2 -> "已签到";
            case 3 -> "已取消";
            case 4 -> "超时未签到释放";
            default -> String.valueOf(status);
        };
    }

    private String formatDt(Object dt) {
        if (dt instanceof LocalDateTime ldt) {
            return ldt.format(DT_FMT);
        }
        return dt == null ? "" : String.valueOf(dt);
    }

    private String csvCell(Object val) {
        String s = val == null ? "" : String.valueOf(val);
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }
}
