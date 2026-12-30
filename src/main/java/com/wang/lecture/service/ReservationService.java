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
public class ReservationService {

    private static final int MIN_CREDIT_SCORE = 60;
    private static final int NO_SHOW_PENALTY = 20;
    private static final DateTimeFormatter SHORT_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ActivityMapper activityMapper;
    private final ReservationMapper reservationMapper;
    private final WaitlistMapper waitlistMapper;
    private final StudentMapper studentMapper;
    private final ActivityService activityService;

    public ReservationService(ActivityMapper activityMapper,
                              ReservationMapper reservationMapper,
                              WaitlistMapper waitlistMapper,
                              StudentMapper studentMapper,
                              ActivityService activityService) {
        this.activityMapper = activityMapper;
        this.reservationMapper = reservationMapper;
        this.waitlistMapper = waitlistMapper;
        this.studentMapper = studentMapper;
        this.activityService = activityService;
    }

    @Transactional(rollbackFor = Exception.class)
    public Result<Reservation> book(Long activityId, String studentNo) {
        if (studentNo == null || studentNo.isBlank()) {
            return Result.fail("请先登录学生账号");
        }

        String creditError = checkStudentCredit(studentNo);
        if (creditError != null) {
            return Result.fail(creditError);
        }

        activityService.syncTimeBasedStatuses();
        // 1. 查看讲座是否存在且处于报名中(1)
        Activity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        String statusError = checkBookableStatusAndWindow(activity);
        if (statusError != null) {
            return Result.fail(statusError);
        }

        // 2. 查该学号是否已有有效报名（1已预约 或 2已签到）
        QueryWrapper<Reservation> query = new QueryWrapper<>();
        query.eq("activity_id", activityId).eq("student_no", studentNo);
        Reservation existing = reservationMapper.selectOne(query);
        if (existing != null && (existing.getStatus() == 1 || existing.getStatus() == 2)) {
            return Result.fail("你已报名过该讲座，请勿重复提交");
        }

        // 3. 校验同期讲座时间冲突
        String conflictError = checkTimeConflict(studentNo, activity);
        if (conflictError != null) {
            return Result.fail(conflictError);
        }

        // 4. 数据库原子扣减 1 个名额（WHERE remaining_quota > 0 防止扣成负数）
        UpdateWrapper<Activity> update = new UpdateWrapper<>();
        update.eq("id", activityId)
                .gt("remaining_quota", 0)
                .setSql("remaining_quota = remaining_quota - 1, version = version + 1");
        int rows = activityMapper.update(null, update);
        if (rows == 0) {
            return Result.fail("手慢了，该讲座名额已满");
        }

        // 5. 写入或恢复预约记录（避免取消后重报触发唯一索引冲突）
        Reservation reservation = upsertActiveReservation(activityId, studentNo, existing);
        return Result.ok(reservation);
    }

    public List<Map<String, Object>> listByStudent(String studentNo) {
        activityService.syncTimeBasedStatuses();
        QueryWrapper<Reservation> query = new QueryWrapper<>();
        query.eq("student_no", studentNo).orderByDesc("id");
        List<Reservation> list = reservationMapper.selectList(query);
        Map<Long, Activity> activityMap = loadActivityMap();

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Reservation r : list) {
            Activity act = activityMap.get(r.getActivityId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", r.getId());
            item.put("activityId", r.getActivityId());
            item.put("studentNo", r.getStudentNo());
            item.put("status", r.getStatus());
            item.put("createdAt", r.getCreatedAt());
            item.put("updatedAt", r.getUpdatedAt());
            if (act != null) {
                item.put("activityTitle", act.getTitle());
                item.put("activityStatus", act.getStatus());
                item.put("startTime", act.getStartTime());
                item.put("endTime", act.getEndTime());
                item.put("durationMinutes", act.getDurationMinutes());
            }
            rows.add(item);
        }
        return rows;
    }

    public List<Map<String, Object>> listWaitlistByStudent(String studentNo) {
        activityService.syncTimeBasedStatuses();
        QueryWrapper<Waitlist> query = new QueryWrapper<>();
        query.eq("student_no", studentNo).orderByDesc("id");
        List<Waitlist> list = waitlistMapper.selectList(query);
        Map<Long, Activity> activityMap = loadActivityMap();

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Waitlist w : list) {
            Activity act = activityMap.get(w.getActivityId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", w.getId());
            item.put("activityId", w.getActivityId());
            item.put("studentNo", w.getStudentNo());
            item.put("status", w.getStatus());
            item.put("createdAt", w.getCreatedAt());
            if (act != null) {
                item.put("activityTitle", act.getTitle());
                item.put("activityStatus", act.getStatus());
            }
            rows.add(item);
        }
        return rows;
    }

    public Result<Waitlist> joinWaitlist(Long activityId, String studentNo) {
        if (studentNo == null || studentNo.isBlank()) {
            return Result.fail("请先登录学生账号");
        }
        String creditError = checkStudentCredit(studentNo);
        if (creditError != null) {
            return Result.fail(creditError);
        }

        activityService.syncTimeBasedStatuses();
        Activity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        String statusError = checkBookableStatusAndWindow(activity);
        if (statusError != null) {
            return Result.fail(statusError);
        }
        if (activity.getRemainingQuota() > 0) {
            return Result.fail("当前还有余票，请直接报名");
        }

        // 已经正式预约或已签到就不能再候补
        QueryWrapper<Reservation> resQuery = new QueryWrapper<>();
        resQuery.eq("activity_id", activityId)
                .eq("student_no", studentNo)
                .in("status", 1, 2);
        if (reservationMapper.selectCount(resQuery) > 0) {
            return Result.fail("你已经预约成功，无需候补");
        }

        // 已经在候补队列里就不能重复排队
        QueryWrapper<Waitlist> waitQuery = new QueryWrapper<>();
        waitQuery.eq("activity_id", activityId)
                .eq("student_no", studentNo)
                .eq("status", 0);
        if (waitlistMapper.selectCount(waitQuery) > 0) {
            return Result.fail("你已在候补队列中，请勿重复排队");
        }

        // 校验同期讲座时间冲突
        String conflictError = checkTimeConflict(studentNo, activity);
        if (conflictError != null) {
            return Result.fail(conflictError);
        }

        Waitlist waitlist = new Waitlist();
        waitlist.setActivityId(activityId);
        waitlist.setStudentNo(studentNo);
        waitlist.setStatus(0);
        waitlistMapper.insert(waitlist);
        return Result.ok(waitlist);
    }

    @Transactional(rollbackFor = Exception.class)
    public Result<String> cancelWaitlist(Long activityId, String studentNo) {
        QueryWrapper<Waitlist> waitQuery = new QueryWrapper<>();
        waitQuery.eq("activity_id", activityId)
                .eq("student_no", studentNo)
                .eq("status", 0);
        Waitlist waitlist = waitlistMapper.selectOne(waitQuery);
        if (waitlist == null) {
            return Result.fail("未找到排队中的候补记录");
        }
        waitlist.setStatus(2);
        waitlistMapper.updateById(waitlist);
        return Result.ok("已成功退出候补队列");
    }

    @Transactional(rollbackFor = Exception.class)
    public Result<String> cancel(Long activityId, String studentNo) {
        activityService.syncTimeBasedStatuses();
        Activity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        if (activity.getStatus() == 2) {
            return Result.fail("该讲座已开始，无法自助取消预约");
        }
        if (activity.getStatus() == 3) {
            return Result.fail("该讲座已结束，无法取消预约");
        }
        if (activity.getStatus() == 4) {
            return Result.fail("该讲座已被主办方取消");
        }

        // 1. 找到这条有效的预约记录，并通过条件原子更新抢占“1 -> 3”状态变更权（防并发重复取消）
        QueryWrapper<Reservation> resQuery = new QueryWrapper<>();
        resQuery.eq("activity_id", activityId)
                .eq("student_no", studentNo)
                .eq("status", 1);
        Reservation reservation = reservationMapper.selectOne(resQuery);
        if (reservation == null) {
            return Result.fail("未找到可取消的预约记录");
        }
        UpdateWrapper<Reservation> cancelUpdate = new UpdateWrapper<>();
        cancelUpdate.eq("id", reservation.getId())
                .eq("status", 1)
                .set("status", 3);
        int changed = reservationMapper.update(null, cancelUpdate);
        if (changed == 0) {
            return Result.fail("该预约已被取消或已签到，请勿重复操作");
        }

        // 2. 只有成功抢占状态变更权的请求，才允许按“高信用优先、同分随机”规则补位或退回名额池
        String promotedStudent = promoteNextOrRestoreQuota(activityId);
        if (promotedStudent != null) {
            return Result.ok("取消成功，已按「高信用优先、同分随机」规则自动补位给候补同学：" + promotedStudent);
        }
        return Result.ok("取消成功，名额已退回名额池");
    }

    @Transactional(rollbackFor = Exception.class)
    public Result<String> checkin(Long activityId, String studentNo, String checkinCode) {
        if (checkinCode == null || checkinCode.isBlank()) {
            return Result.fail("请输入现场大屏展示的 6 位动态签到码");
        }

        activityService.syncTimeBasedStatuses();
        Activity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        if (activity.getStatus() == 3) {
            return Result.fail("该讲座已结束，签到通道已关闭");
        }
        if (activity.getStatus() == 4) {
            return Result.fail("该讲座已取消，无法签到");
        }

        // 校验管理员是否已开启现场签到码且在有效期内
        if (activity.getCheckinCode() == null || activity.getCheckinCode().isBlank()) {
            return Result.fail("管理员尚未开启现场签到，请等待现场公布 6 位签到码");
        }
        if (activity.getCheckinCodeExpireAt() != null
                && LocalDateTime.now().isAfter(activity.getCheckinCodeExpireAt())) {
            return Result.fail("当前签到码已过期，请查看大屏最新签到码");
        }
        if (!activity.getCheckinCode().equals(checkinCode.trim())) {
            return Result.fail("签到码错误，请核对教室大屏上的 6 位动态签到码");
        }

        QueryWrapper<Reservation> query = new QueryWrapper<>();
        query.eq("activity_id", activityId).eq("student_no", studentNo);
        Reservation reservation = reservationMapper.selectOne(query);
        if (reservation == null) {
            return Result.fail("未找到你的预约记录，无法签到");
        }
        if (reservation.getStatus() == 2) {
            return Result.fail("你已完成签到，请勿重复签到");
        }
        if (reservation.getStatus() != 1) {
            return Result.fail("该预约已取消或已超时释放，无法签到");
        }

        // 条件原子更新“1 -> 2”，防并发签到与超时释放冲突
        UpdateWrapper<Reservation> checkinUpdate = new UpdateWrapper<>();
        checkinUpdate.eq("id", reservation.getId())
                .eq("status", 1)
                .set("status", 2);
        if (reservationMapper.update(null, checkinUpdate) == 0) {
            return Result.fail("签到状态已变更，请刷新后查看");
        }
        return Result.ok("现场动态码核验通过，签到成功！");
    }

    @Transactional(rollbackFor = Exception.class)
    public Result<String> releaseUnchecked(Long activityId) {
        activityService.syncTimeBasedStatuses();
        Activity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        if (activity.getStatus() == 3) {
            return Result.fail("该讲座已结束，无需释放名额");
        }
        if (activity.getStatus() == 4) {
            return Result.fail("该讲座已取消，无需释放名额");
        }

        // 查找所有“已预约(1)但未签到(2)”的记录
        QueryWrapper<Reservation> query = new QueryWrapper<>();
        query.eq("activity_id", activityId).eq("status", 1);
        List<Reservation> uncheckedList = reservationMapper.selectList(query);
        if (uncheckedList.isEmpty()) {
            return Result.ok("当前没有超时未签到的预约记录");
        }

        int releasedCount = 0;
        int promotedCount = 0;
        int restoredCount = 0;
        for (Reservation item : uncheckedList) {
            // 条件原子抢占“1 -> 4”，确保每个未签到名额只扣分一次、只释放一次
            UpdateWrapper<Reservation> releaseUpdate = new UpdateWrapper<>();
            releaseUpdate.eq("id", item.getId())
                    .eq("status", 1)
                    .set("status", 4);
            if (reservationMapper.update(null, releaseUpdate) == 0) {
                continue;
            }
            releasedCount++;

            // 爽约扣减信用分（每次 -20 分，最低 0 分）并累计爽约次数
            UpdateWrapper<Student> penalty = new UpdateWrapper<>();
            penalty.eq("student_no", item.getStudentNo())
                    .setSql("no_show_count = no_show_count + 1, credit_score = GREATEST(0, credit_score - " + NO_SHOW_PENALTY + ")");
            studentMapper.update(null, penalty);

            String promotedStudent = promoteNextOrRestoreQuota(activityId);
            if (promotedStudent != null) {
                promotedCount++;
            } else {
                restoredCount++;
            }
        }
        if (releasedCount == 0) {
            return Result.ok("未签到记录已被其他请求处理完毕");
        }
        return Result.ok("已释放 " + releasedCount + " 个未签到名额（已扣除爽约学生各 "
                + NO_SHOW_PENALTY + " 信用分）：自动补位 " + promotedCount + " 人，退回名额池 " + restoredCount + " 个");
    }

    private String checkStudentCredit(String studentNo) {
        Student student = studentMapper.selectOne(new QueryWrapper<Student>().eq("student_no", studentNo));
        if (student == null) {
            return "学生账号不存在，请先注册登录";
        }
        int score = student.getCreditScore() == null ? 100 : student.getCreditScore();
        if (score < MIN_CREDIT_SCORE) {
            return "你的当前信用分为 " + score + " 分（低于 " + MIN_CREDIT_SCORE + " 分），因多次爽约已限制预约，请联系管理员申诉恢复";
        }
        return null;
    }

    private String checkBookableStatusAndWindow(Activity activity) {
        if (activity.getStatus() == 2) {
            return "该讲座已开始，报名通道已关闭";
        }
        if (activity.getStatus() == 3) {
            return "该讲座已结束，无法报名";
        }
        if (activity.getStatus() == 4) {
            return "该讲座已取消，无法报名";
        }
        if (activity.getStatus() != 1) {
            return "该讲座当前未开放报名";
        }
        LocalDateTime now = LocalDateTime.now();
        if (activity.getRegisterStart() != null && now.isBefore(activity.getRegisterStart())) {
            return "尚未到开放报名时间（开放时间：" + activity.getRegisterStart().format(SHORT_FMT) + "）";
        }
        if (activity.getRegisterEnd() != null && now.isAfter(activity.getRegisterEnd())) {
            return "已过报名截止时间（截止时间：" + activity.getRegisterEnd().format(SHORT_FMT) + "）";
        }
        return null;
    }

    private String checkTimeConflict(String studentNo, Activity target) {
        if (target.getStartTime() == null || target.getEndTime() == null) {
            return null;
        }
        List<Reservation> myActive = reservationMapper.selectList(
                new QueryWrapper<Reservation>().eq("student_no", studentNo).in("status", 1, 2));
        if (myActive.isEmpty()) {
            return null;
        }
        Map<Long, Activity> activityMap = loadActivityMap();
        for (Reservation r : myActive) {
            if (r.getActivityId().equals(target.getId())) {
                continue;
            }
            Activity other = activityMap.get(r.getActivityId());
            if (other == null || (other.getStatus() != 1 && other.getStatus() != 2)) {
                continue;
            }
            if (other.getStartTime() == null || other.getEndTime() == null) {
                continue;
            }
            boolean overlaps = other.getStartTime().isBefore(target.getEndTime())
                    && target.getStartTime().isBefore(other.getEndTime());
            if (overlaps) {
                return "时间冲突：你已预约同期讲座《" + other.getTitle() + "》（"
                        + other.getStartTime().format(SHORT_FMT) + " ~ "
                        + other.getEndTime().toLocalTime().toString().substring(0, 5) + "），无法重复占位";
            }
        }
        return null;
    }

    private Reservation upsertActiveReservation(Long activityId, String studentNo, Reservation existing) {
        if (existing != null) {
            existing.setStatus(1);
            reservationMapper.updateById(existing);
            return existing;
        }
        Reservation reservation = new Reservation();
        reservation.setActivityId(activityId);
        reservation.setStudentNo(studentNo);
        reservation.setStatus(1);
        reservationMapper.insert(reservation);
        return reservation;
    }

    private String promoteNextOrRestoreQuota(Long activityId) {
        Activity activity = activityMapper.selectById(activityId);
        if (activity == null || (activity.getStatus() != 1 && activity.getStatus() != 2)) {
            return null;
        }

        // 1. 事务内按 id 升序加行锁（FOR UPDATE）锁定本场所有排队中的候补记录，防止并发双转正与交叉死锁
        QueryWrapper<Waitlist> waitQuery = new QueryWrapper<>();
        waitQuery.eq("activity_id", activityId)
                .eq("status", 0)
                .orderByAsc("id")
                .last("FOR UPDATE");
        List<Waitlist> pendingList = waitlistMapper.selectList(waitQuery);

        List<Waitlist> eligibleList = new ArrayList<>();
        Map<String, Integer> scoreMap = new HashMap<>();

        // 2. 对所有排队候补做二次资格校验（信用分 ≥ 60、未重复报名、无同期冲突），不合格标记跳过
        for (Waitlist candidate : pendingList) {
            String studentNo = candidate.getStudentNo();
            Student student = studentMapper.selectOne(new QueryWrapper<Student>().eq("student_no", studentNo));
            int credit = (student == null || student.getCreditScore() == null) ? -1 : student.getCreditScore();
            if (student == null || credit < MIN_CREDIT_SCORE || !isEligibleForPromotion(studentNo, activity)) {
                UpdateWrapper<Waitlist> skipUpdate = new UpdateWrapper<>();
                skipUpdate.eq("id", candidate.getId())
                        .eq("status", 0)
                        .set("status", 2);
                waitlistMapper.update(null, skipUpdate);
                continue;
            }
            eligibleList.add(candidate);
            scoreMap.put(studentNo, credit);
        }

        // 3. 优先选取当前信用分最高的候补者；若最高分有多人并列，则随机抽取 1 人转正
        if (!eligibleList.isEmpty()) {
            int maxCredit = eligibleList.stream()
                    .mapToInt(w -> scoreMap.getOrDefault(w.getStudentNo(), 0))
                    .max()
                    .orElse(0);

            List<Waitlist> topCandidates = eligibleList.stream()
                    .filter(w -> scoreMap.getOrDefault(w.getStudentNo(), 0) == maxCredit)
                    .toList();

            Waitlist chosen = topCandidates.size() == 1
                    ? topCandidates.get(0)
                    : topCandidates.get(RANDOM.nextInt(topCandidates.size()));

            UpdateWrapper<Waitlist> claimUpdate = new UpdateWrapper<>();
            claimUpdate.eq("id", chosen.getId())
                    .eq("status", 0)
                    .set("status", 1);
            if (waitlistMapper.update(null, claimUpdate) == 1) {
                String winnerNo = chosen.getStudentNo();
                QueryWrapper<Reservation> existingQuery = new QueryWrapper<>();
                existingQuery.eq("activity_id", activityId).eq("student_no", winnerNo);
                Reservation existing = reservationMapper.selectOne(existingQuery);
                upsertActiveReservation(activityId, winnerNo, existing);
                return winnerNo;
            }
        }

        // 无合格候补者：将名额安全退回名额池（兜底保证 remaining_quota 不超过 total_quota）
        UpdateWrapper<Activity> restore = new UpdateWrapper<>();
        restore.eq("id", activityId)
                .apply("remaining_quota < total_quota")
                .setSql("remaining_quota = remaining_quota + 1, version = version + 1");
        activityMapper.update(null, restore);
        return null;
    }

    private boolean isEligibleForPromotion(String studentNo, Activity target) {
        if (checkStudentCredit(studentNo) != null) {
            return false;
        }
        QueryWrapper<Reservation> dupQuery = new QueryWrapper<>();
        dupQuery.eq("activity_id", target.getId())
                .eq("student_no", studentNo)
                .in("status", 1, 2);
        if (reservationMapper.selectCount(dupQuery) > 0) {
            return false;
        }
        return checkTimeConflict(studentNo, target) == null;
    }

    private Map<Long, Activity> loadActivityMap() {
        List<Activity> all = activityMapper.selectList(null);
        Map<Long, Activity> map = new HashMap<>();
        for (Activity a : all) {
            map.put(a.getId(), a);
        }
        return map;
    }
}
