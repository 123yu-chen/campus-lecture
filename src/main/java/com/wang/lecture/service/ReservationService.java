package com.wang.lecture.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.wang.lecture.common.Result;
import com.wang.lecture.entity.Activity;
import com.wang.lecture.entity.Reservation;
import com.wang.lecture.entity.Student;
import com.wang.lecture.entity.Waitlist;
import com.wang.lecture.entity.WaitlistBatch;
import com.wang.lecture.mapper.ActivityMapper;
import com.wang.lecture.mapper.ReservationMapper;
import com.wang.lecture.mapper.StudentMapper;
import com.wang.lecture.mapper.WaitlistBatchMapper;
import com.wang.lecture.mapper.WaitlistMapper;
import jakarta.annotation.PostConstruct;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {

    private static final int MIN_CREDIT_SCORE = 60;
    private static final int NO_SHOW_PENALTY = 20;
    private static final DateTimeFormatter SHORT_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ActivityMapper activityMapper;
    private final ReservationMapper reservationMapper;
    private final WaitlistMapper waitlistMapper;
    private final WaitlistBatchMapper waitlistBatchMapper;
    private final StudentMapper studentMapper;
    private final ActivityService activityService;

    /**
     * 轻量待处理候补讲座集合：空闲时定时任务零 SQL 刷屏，
     * 启动时自动从库中恢复待处理讲座，入队或释放名额时加入，处理完自动移出。
     */
    private final Set<Long> pendingPromotionActivities = ConcurrentHashMap.newKeySet();

    @Value("${lecture.waitlist.batch-window-seconds:3}")
    private int batchWindowSeconds;

    public ReservationService(ActivityMapper activityMapper,
                              ReservationMapper reservationMapper,
                              WaitlistMapper waitlistMapper,
                              WaitlistBatchMapper waitlistBatchMapper,
                              StudentMapper studentMapper,
                              ActivityService activityService) {
        this.activityMapper = activityMapper;
        this.reservationMapper = reservationMapper;
        this.waitlistMapper = waitlistMapper;
        this.waitlistBatchMapper = waitlistBatchMapper;
        this.studentMapper = studentMapper;
        this.activityService = activityService;
    }

    @PostConstruct
    public void recoverPendingActivitiesOnStartup() {
        List<Long> ids = waitlistMapper.selectActivityIdsWithPendingWaitlistAndQuota();
        if (ids != null) {
            pendingPromotionActivities.addAll(ids);
        }
    }

    public Set<Long> getPendingPromotionActivitiesSnapshot() {
        return Set.copyOf(pendingPromotionActivities);
    }

    /**
     * 学生实名预约（统一锁顺序：activity -> student -> reservation）
     */
    @Transactional(rollbackFor = Exception.class)
    public Result<Reservation> book(Long activityId, String studentNo) {
        if (studentNo == null || studentNo.isBlank()) {
            return Result.fail("请先登录学生账号");
        }

        // 1. 先锁讲座行，统一锁顺序并防止并发名额/候补竞态
        Activity activity = lockActivity(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        syncSingleActivityStatusLocked(activity);

        String statusError = checkBookableStatusAndWindow(activity);
        if (statusError != null) {
            return Result.fail(statusError);
        }

        // 若已有排队中的候补批次，先尝试结算已关闭批次，防止未关闭窗口内的空额被路人截胡
        if (hasPendingWaitlist(activityId)) {
            promoteClosedWaitlistLocked(activity);
            if (hasPendingWaitlist(activityId)) {
                pendingPromotionActivities.add(activityId);
                return Result.fail("当前有候补批次正在等待结算，请先加入候补排队");
            }
        }

        // 2. 再锁学生行（串行化同一学生的并发预约，防止同时报两场时间冲突讲座）
        Student student = lockStudent(studentNo);
        String creditError = checkStudentCredit(student);
        if (creditError != null) {
            return Result.fail(creditError);
        }

        // 3. 当前读防重复报名
        QueryWrapper<Reservation> dupQuery = new QueryWrapper<>();
        dupQuery.eq("activity_id", activityId).eq("student_no", studentNo).last("FOR UPDATE");
        Reservation existing = reservationMapper.selectOne(dupQuery);
        if (existing != null && (existing.getStatus() == 1 || existing.getStatus() == 2)) {
            return Result.fail("你已报名过该讲座，请勿重复提交");
        }

        // 4. 当前读校验同期讲座时间冲突
        String conflictError = checkTimeConflictCurrentRead(studentNo, activity);
        if (conflictError != null) {
            return Result.fail(conflictError);
        }

        // 5. 条件原子扣减 1 个名额（WHERE id = ? AND remaining_quota > 0）
        UpdateWrapper<Activity> update = new UpdateWrapper<>();
        update.eq("id", activityId)
                .gt("remaining_quota", 0)
                .setSql("remaining_quota = remaining_quota - 1, version = version + 1");
        int rows = activityMapper.update(null, update);
        if (rows == 0) {
            return Result.fail("手慢了，该讲座名额已满");
        }

        // 6. 写入或恢复预约记录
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
            item.put("batchNo", w.getBatchNo());
            item.put("creditScoreSnapshot", w.getCreditScoreSnapshot());
            item.put("status", w.getStatus());
            item.put("skipReason", w.getSkipReason());
            item.put("createdAt", w.getCreatedAt());
            if (act != null) {
                item.put("activityTitle", act.getTitle());
                item.put("activityStatus", act.getStatus());
            }
            rows.add(item);
        }
        return rows;
    }

    /**
     * 加入候补队列（3 秒短时间窗口分批 + 信用分快照 + 持久化随机排序值）
     * 统一锁顺序：activity -> student -> waitlist_batch / waitlist
     */
    @Transactional(rollbackFor = Exception.class)
    public Result<Waitlist> joinWaitlist(Long activityId, String studentNo) {
        if (studentNo == null || studentNo.isBlank()) {
            return Result.fail("请先登录学生账号");
        }

        // 1. 锁讲座
        Activity activity = lockActivity(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        syncSingleActivityStatusLocked(activity);

        String statusError = checkBookableStatusAndWindow(activity);
        if (statusError != null) {
            return Result.fail(statusError);
        }

        // 如果尚有余票且没有任何候补批次正在等待结算，请直接预约
        boolean pendingExists = hasPendingWaitlist(activityId);
        if (activity.getRemainingQuota() > 0 && !pendingExists) {
            return Result.fail("当前还有余票，请直接报名");
        }

        // 2. 锁学生
        Student student = lockStudent(studentNo);
        String creditError = checkStudentCredit(student);
        if (creditError != null) {
            return Result.fail(creditError);
        }

        // 3. 校验未有效预约、未重复排队、无同期时间冲突
        QueryWrapper<Reservation> resQuery = new QueryWrapper<>();
        resQuery.eq("activity_id", activityId).eq("student_no", studentNo).in("status", 1, 2).last("FOR UPDATE");
        if (reservationMapper.selectCount(resQuery) > 0) {
            return Result.fail("你已经预约成功，无需候补");
        }

        QueryWrapper<Waitlist> waitQuery = new QueryWrapper<>();
        waitQuery.eq("activity_id", activityId).eq("student_no", studentNo).eq("status", 0).last("FOR UPDATE");
        if (waitlistMapper.selectCount(waitQuery) > 0) {
            return Result.fail("你已在候补队列中，请勿重复排队");
        }

        String conflictError = checkTimeConflictCurrentRead(studentNo, activity);
        if (conflictError != null) {
            return Result.fail(conflictError);
        }

        // 4. 在讲座行锁内获取或开启新的短时间窗口批次（默认 3 秒）
        LocalDateTime now = LocalDateTime.now();
        WaitlistBatch batch = getOrCreateOpenBatchLocked(activityId, now);

        // 5. 生成入队时持久化的信用分快照和随机排序值（不随后续刷新抖动）
        int snapshotScore = student.getCreditScore() == null ? 100 : student.getCreditScore();
        long randomOrder = ThreadLocalRandom.current().nextLong(Long.MAX_VALUE);

        Waitlist waitlist = new Waitlist();
        waitlist.setActivityId(activityId);
        waitlist.setStudentNo(studentNo);
        waitlist.setBatchNo(batch.getBatchNo());
        waitlist.setCreditScoreSnapshot(snapshotScore);
        waitlist.setRandomOrder(randomOrder);
        waitlist.setStatus(0);
        waitlistMapper.insert(waitlist);

        if (activity.getRemainingQuota() > 0) {
            pendingPromotionActivities.add(activityId);
        }
        return Result.ok(waitlist);
    }

    /**
     * 主动退出候补（统一锁顺序：activity -> waitlist 条件抢占）
     */
    @Transactional(rollbackFor = Exception.class)
    public Result<String> cancelWaitlist(Long activityId, String studentNo) {
        Activity activity = lockActivity(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        UpdateWrapper<Waitlist> cancelUpdate = new UpdateWrapper<>();
        cancelUpdate.eq("activity_id", activityId)
                .eq("student_no", studentNo)
                .eq("status", 0)
                .set("status", 2);
        int changed = waitlistMapper.update(null, cancelUpdate);
        if (changed == 0) {
            return Result.fail("未找到排队中的候补记录，可能已转正或已退出");
        }
        return Result.ok("已成功退出候补队列");
    }

    /**
     * 取消预约（统一锁顺序：activity -> student -> reservation 条件原子抢占）
     */
    @Transactional(rollbackFor = Exception.class)
    public Result<String> cancel(Long activityId, String studentNo) {
        Activity activity = lockActivity(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        syncSingleActivityStatusLocked(activity);

        if (activity.getStatus() == 2) {
            return Result.fail("该讲座已开始，无法自助取消预约");
        }
        if (activity.getStatus() == 3) {
            return Result.fail("该讲座已结束，无法取消预约");
        }
        if (activity.getStatus() == 4) {
            return Result.fail("该讲座已被主办方取消");
        }

        lockStudent(studentNo);

        // 条件原子更新抢占“1 -> 3”状态变更权（防并发重复取消）
        UpdateWrapper<Reservation> cancelUpdate = new UpdateWrapper<>();
        cancelUpdate.eq("activity_id", activityId)
                .eq("student_no", studentNo)
                .eq("status", 1)
                .set("status", 3);
        int changed = reservationMapper.update(null, cancelUpdate);
        if (changed == 0) {
            return Result.fail("未找到可取消的有效预约记录，请勿重复操作");
        }

        // 先将名额安全退回名额池，再尝试结算已关闭候补批次（零名额丢失）
        restoreOneQuotaLocked(activity);
        List<String> promoted = promoteClosedWaitlistLocked(activity);
        if (!promoted.isEmpty()) {
            return Result.ok("取消成功，已按「批次优先、高信用优先、同分随机」规则自动补位给候补同学：" + promoted.get(0));
        }
        if (hasPendingWaitlist(activityId)) {
            pendingPromotionActivities.add(activityId);
            return Result.ok("取消成功，当前有候补批次（" + batchWindowSeconds + " 秒窗口）正在汇总，窗口关闭后将自动补位");
        }
        return Result.ok("取消成功，名额已退回名额池");
    }

    /**
     * 现场动态码核销签到（条件原子抢占 1 -> 2）
     */
    @Transactional(rollbackFor = Exception.class)
    public Result<String> checkin(Long activityId, String studentNo, String checkinCode) {
        if (checkinCode == null || checkinCode.isBlank()) {
            return Result.fail("请输入现场大屏展示的 6 位动态签到码");
        }

        Activity activity = lockActivity(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        syncSingleActivityStatusLocked(activity);

        if (activity.getStatus() == 3) {
            return Result.fail("该讲座已结束，签到通道已关闭");
        }
        if (activity.getStatus() == 4) {
            return Result.fail("该讲座已取消，无法签到");
        }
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
        query.eq("activity_id", activityId).eq("student_no", studentNo).last("FOR UPDATE");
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

        UpdateWrapper<Reservation> checkinUpdate = new UpdateWrapper<>();
        checkinUpdate.eq("id", reservation.getId())
                .eq("status", 1)
                .set("status", 2);
        if (reservationMapper.update(null, checkinUpdate) == 0) {
            return Result.fail("签到状态已变更，请刷新后查看");
        }
        return Result.ok("现场动态码核验通过，签到成功！");
    }

    /**
     * 管理员释放超时未签到名额（统一锁顺序：activity -> student -> reservation）
     */
    @Transactional(rollbackFor = Exception.class)
    public Result<String> releaseUnchecked(Long activityId) {
        Activity activity = lockActivity(activityId);
        if (activity == null) {
            return Result.fail("讲座不存在");
        }
        syncSingleActivityStatusLocked(activity);

        if (activity.getStatus() == 3) {
            return Result.fail("该讲座已结束，无需释放名额");
        }
        if (activity.getStatus() == 4) {
            return Result.fail("该讲座已取消，无需释放名额");
        }

        QueryWrapper<Reservation> query = new QueryWrapper<>();
        query.eq("activity_id", activityId).eq("status", 1).orderByAsc("student_no");
        List<Reservation> uncheckedList = reservationMapper.selectList(query);
        if (uncheckedList.isEmpty()) {
            return Result.ok("当前没有超时未签到的预约记录");
        }

        int releasedCount = 0;
        for (Reservation item : uncheckedList) {
            lockStudent(item.getStudentNo());

            UpdateWrapper<Reservation> releaseUpdate = new UpdateWrapper<>();
            releaseUpdate.eq("id", item.getId())
                    .eq("status", 1)
                    .set("status", 4);
            if (reservationMapper.update(null, releaseUpdate) == 0) {
                continue;
            }
            releasedCount++;

            UpdateWrapper<Student> penalty = new UpdateWrapper<>();
            penalty.eq("student_no", item.getStudentNo())
                    .setSql("no_show_count = no_show_count + 1, credit_score = GREATEST(0, credit_score - " + NO_SHOW_PENALTY + ")");
            studentMapper.update(null, penalty);

            restoreOneQuotaLocked(activity);
        }

        if (releasedCount == 0) {
            return Result.ok("未签到记录已被其他请求处理完毕");
        }

        List<String> promoted = promoteClosedWaitlistLocked(activity);
        int promotedCount = promoted.size();
        int remainingAfter = releasedCount - promotedCount;
        boolean waitingOpenBatch = remainingAfter > 0 && hasPendingWaitlist(activityId);
        if (waitingOpenBatch) {
            pendingPromotionActivities.add(activityId);
            return Result.ok("已释放 " + releasedCount + " 个未签到名额（各扣 " + NO_SHOW_PENALTY
                    + " 信用分）：立即补位 " + promotedCount + " 人，余下 " + remainingAfter
                    + " 个名额等待当前候补窗口关闭后自动补位");
        }
        return Result.ok("已释放 " + releasedCount + " 个未签到名额（各扣 " + NO_SHOW_PENALTY
                + " 信用分）：自动补位 " + promotedCount + " 人，退回名额池 " + remainingAfter + " 个");
    }

    /**
     * 供 @Scheduled 定时任务与测试调用：结算某讲座所有已关闭批次的候补转正
     */
    @Transactional(rollbackFor = Exception.class)
    public List<String> promoteClosedWaitlist(Long activityId) {
        Activity activity = lockActivity(activityId);
        if (activity == null) {
            pendingPromotionActivities.remove(activityId);
            return List.of();
        }
        syncSingleActivityStatusLocked(activity);

        if ((activity.getStatus() != 1 && activity.getStatus() != 2) || activity.getRemainingQuota() <= 0) {
            pendingPromotionActivities.remove(activityId);
            return List.of();
        }

        List<String> promoted = promoteClosedWaitlistLocked(activity);
        if (activity.getRemainingQuota() <= 0 || !hasPendingWaitlist(activityId)) {
            pendingPromotionActivities.remove(activityId);
        }
        return promoted;
    }

    /**
     * 已持有 activity 行锁时的核心候补转正循环：
     * 仅处理 closed_at <= now 的已关闭批次，按 batch_no ASC, credit_score_snapshot DESC, random_order ASC, id ASC 依次转正。
     */
    private List<String> promoteClosedWaitlistLocked(Activity activity) {
        List<String> promotedStudents = new ArrayList<>();
        if (activity.getStatus() != 1 && activity.getStatus() != 2) {
            return promotedStudents;
        }

        LocalDateTime now = LocalDateTime.now();
        while (activity.getRemainingQuota() > 0) {
            Waitlist candidate = waitlistMapper.selectTopClosedCandidate(activity.getId(), now);
            if (candidate == null) {
                break;
            }

            // 按统一锁顺序：已持 activity 锁 -> 锁 student
            Student student = lockStudent(candidate.getStudentNo());
            String skipReason = evaluatePromotionEligibility(student, activity);
            if (skipReason != null) {
                UpdateWrapper<Waitlist> skipUpdate = new UpdateWrapper<>();
                skipUpdate.eq("id", candidate.getId())
                        .eq("status", 0)
                        .set("status", 3)
                        .set("skip_reason", skipReason);
                waitlistMapper.update(null, skipUpdate);
                continue;
            }

            // 条件原子抢占候补状态（0 -> 1）
            UpdateWrapper<Waitlist> claimUpdate = new UpdateWrapper<>();
            claimUpdate.eq("id", candidate.getId())
                    .eq("status", 0)
                    .set("status", 1);
            if (waitlistMapper.update(null, claimUpdate) != 1) {
                continue;
            }

            // 扣减 1 个名额并生成/恢复正式预约单
            UpdateWrapper<Activity> dec = new UpdateWrapper<>();
            dec.eq("id", activity.getId())
                    .gt("remaining_quota", 0)
                    .setSql("remaining_quota = remaining_quota - 1, version = version + 1");
            if (activityMapper.update(null, dec) != 1) {
                throw new IllegalStateException("扣减候补转正名额失败，触发事务回滚");
            }
            activity.setRemainingQuota(activity.getRemainingQuota() - 1);

            QueryWrapper<Reservation> existingQuery = new QueryWrapper<>();
            existingQuery.eq("activity_id", activity.getId()).eq("student_no", candidate.getStudentNo()).last("FOR UPDATE");
            Reservation existing = reservationMapper.selectOne(existingQuery);
            upsertActiveReservation(activity.getId(), candidate.getStudentNo(), existing);
            promotedStudents.add(candidate.getStudentNo());
        }
        return promotedStudents;
    }

    private WaitlistBatch getOrCreateOpenBatchLocked(Long activityId, LocalDateTime now) {
        QueryWrapper<WaitlistBatch> query = new QueryWrapper<>();
        query.eq("activity_id", activityId).orderByDesc("batch_no").last("LIMIT 1");
        WaitlistBatch latest = waitlistBatchMapper.selectOne(query);
        if (latest != null && !now.isAfter(latest.getClosedAt())) {
            return latest;
        }
        long nextBatchNo = latest == null ? 1L : latest.getBatchNo() + 1L;
        int windowSec = Math.max(1, batchWindowSeconds);
        WaitlistBatch created = new WaitlistBatch();
        created.setActivityId(activityId);
        created.setBatchNo(nextBatchNo);
        created.setOpenedAt(now);
        created.setClosedAt(now.plusSeconds(windowSec));
        waitlistBatchMapper.insert(created);
        return created;
    }

    private void restoreOneQuotaLocked(Activity activity) {
        UpdateWrapper<Activity> restore = new UpdateWrapper<>();
        restore.eq("id", activity.getId())
                .apply("remaining_quota < total_quota")
                .setSql("remaining_quota = remaining_quota + 1, version = version + 1");
        if (activityMapper.update(null, restore) == 1) {
            activity.setRemainingQuota(activity.getRemainingQuota() + 1);
        }
    }

    private Activity lockActivity(Long activityId) {
        return activityMapper.selectOne(new QueryWrapper<Activity>().eq("id", activityId).last("FOR UPDATE"));
    }

    private Student lockStudent(String studentNo) {
        return studentMapper.selectOne(new QueryWrapper<Student>().eq("student_no", studentNo).last("FOR UPDATE"));
    }

    private boolean hasPendingWaitlist(Long activityId) {
        return waitlistMapper.selectCount(
                new QueryWrapper<Waitlist>().eq("activity_id", activityId).eq("status", 0)) > 0;
    }

    private void syncSingleActivityStatusLocked(Activity activity) {
        if (activity.getStatus() != 1 && activity.getStatus() != 2) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        if (activity.getEndTime() != null && !now.isBefore(activity.getEndTime())) {
            activity.setStatus(3);
            activityMapper.updateById(activity);
        } else if (activity.getStatus() == 1
                && activity.getStartTime() != null
                && !now.isBefore(activity.getStartTime())) {
            activity.setStatus(2);
            activityMapper.updateById(activity);
        }
    }

    private String checkStudentCredit(Student student) {
        if (student == null) {
            return "学生账号不存在，请先注册登录";
        }
        int score = student.getCreditScore() == null ? 100 : student.getCreditScore();
        if (score < MIN_CREDIT_SCORE) {
            return "你的当前信用分为 " + score + " 分（低于 " + MIN_CREDIT_SCORE + " 分），因多次爽约已限制预约，请联系管理员申诉恢复";
        }
        return null;
    }

    private String evaluatePromotionEligibility(Student student, Activity target) {
        if (student == null) {
            return "学生账号不存在";
        }
        int score = student.getCreditScore() == null ? 100 : student.getCreditScore();
        if (score < MIN_CREDIT_SCORE) {
            return "转正时信用分不足60分（当前 " + score + " 分）";
        }
        QueryWrapper<Reservation> dupQuery = new QueryWrapper<>();
        dupQuery.eq("activity_id", target.getId())
                .eq("student_no", student.getStudentNo())
                .in("status", 1, 2)
                .last("FOR UPDATE");
        if (reservationMapper.selectCount(dupQuery) > 0) {
            return "已持有本场讲座有效预约";
        }
        String conflict = checkTimeConflictCurrentRead(student.getStudentNo(), target);
        if (conflict != null) {
            return "转正时存在同期讲座时间冲突";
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

    private String checkTimeConflictCurrentRead(String studentNo, Activity target) {
        if (target.getStartTime() == null || target.getEndTime() == null) {
            return null;
        }
        // 使用 FOR UPDATE 当前读，避免 InnoDB REPEATABLE READ 旧快照漏检刚提交的并发冲突预约
        List<Reservation> myActive = reservationMapper.selectList(
                new QueryWrapper<Reservation>()
                        .eq("student_no", studentNo)
                        .in("status", 1, 2)
                        .last("FOR UPDATE"));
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

    private Map<Long, Activity> loadActivityMap() {
        List<Activity> all = activityMapper.selectList(null);
        Map<Long, Activity> map = new HashMap<>();
        for (Activity a : all) {
            map.put(a.getId(), a);
        }
        return map;
    }
}
