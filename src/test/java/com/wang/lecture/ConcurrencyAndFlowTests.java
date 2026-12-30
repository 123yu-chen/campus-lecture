package com.wang.lecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.wang.lecture.common.PasswordUtil;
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
import com.wang.lecture.service.ReservationService;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class ConcurrencyAndFlowTests {

    @Autowired
    private ReservationService reservationService;
    @Autowired
    private ActivityMapper activityMapper;
    @Autowired
    private StudentMapper studentMapper;
    @Autowired
    private ReservationMapper reservationMapper;
    @Autowired
    private WaitlistMapper waitlistMapper;
    @Autowired
    private WaitlistBatchMapper waitlistBatchMapper;

    @Test
    void testFiftyConcurrentBookingsForTenSeatsNoOversell() throws Exception {
        String tag = "TC" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        Activity act = insertTestActivity("并发压测讲座-" + tag, 10, LocalDateTime.now().plusDays(10));
        List<String> studentNos = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            String no = tag + String.format("%02d", i);
            insertTestStudent(no, 100);
            studentNos.add(no);
        }

        try {
            ExecutorService pool = Executors.newFixedThreadPool(50);
            CountDownLatch ready = new CountDownLatch(50);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(50);
            AtomicInteger successCount = new AtomicInteger(0);

            for (String no : studentNos) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        Result<Reservation> res = reservationService.book(act.getId(), no);
                        if (res.code() == 0) {
                            successCount.incrementAndGet();
                        }
                    } catch (Exception ignored) {
                        // 并发冲突由事务自动回滚
                    } finally {
                        done.countDown();
                    }
                });
            }

            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            assertTrue(done.await(30, TimeUnit.SECONDS));
            pool.shutdownNow();

            Activity latest = activityMapper.selectById(act.getId());
            long dbBooked = reservationMapper.selectCount(
                    new QueryWrapper<Reservation>().eq("activity_id", act.getId()).eq("status", 1));

            assertEquals(10, successCount.get(), "50 并发抢 10 席，成功数应恰好为 10");
            assertEquals(0, latest.getRemainingQuota(), "数据库剩余名额应恰好归零，绝不为负");
            assertEquals(10L, dbBooked, "数据库有效预约记录数应恰好为 10");
        } finally {
            cleanup(List.of(act.getId()), studentNos);
        }
    }

    @Test
    void testConcurrentDuplicateBookAndDuplicateCancelIdempotency() throws Exception {
        String tag = "TI" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        Activity act = insertTestActivity("幂等测试讲座-" + tag, 5, LocalDateTime.now().plusDays(12));
        String studentNo = tag + "01";
        insertTestStudent(studentNo, 100);

        try {
            int bookSuccess = runConcurrent(20, () -> reservationService.book(act.getId(), studentNo).code() == 0);
            Activity afterBook = activityMapper.selectById(act.getId());
            long bookedRows = reservationMapper.selectCount(
                    new QueryWrapper<Reservation>().eq("activity_id", act.getId()).eq("student_no", studentNo).eq("status", 1));
            assertEquals(1, bookSuccess, "同一学生并发重复报名应只成功 1 次");
            assertEquals(4, afterBook.getRemainingQuota(), "余票应只扣减 1 个");
            assertEquals(1L, bookedRows);

            int cancelSuccess = runConcurrent(20, () -> reservationService.cancel(act.getId(), studentNo).code() == 0);
            Activity afterCancel = activityMapper.selectById(act.getId());
            assertEquals(1, cancelSuccess, "同一预约并发重复取消应只成功 1 次");
            assertEquals(5, afterCancel.getRemainingQuota(), "名额应精准退回至 5，绝不重复释放");
        } finally {
            cleanup(List.of(act.getId()), List.of(studentNo));
        }
    }

    @Test
    void testSameStudentConcurrentConflictBookingsOnlyOneSucceeds() throws Exception {
        String tag = "TX" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        LocalDateTime overlapStart = LocalDateTime.now().plusDays(13);
        Activity actA = insertTestActivity("冲突并发A-" + tag, 5, overlapStart);
        Activity actB = insertTestActivity("冲突并发B-" + tag, 5, overlapStart.plusMinutes(30));
        String studentNo = tag + "01";
        insertTestStudent(studentNo, 100);

        try {
            ExecutorService pool = Executors.newFixedThreadPool(10);
            CountDownLatch ready = new CountDownLatch(10);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(10);
            AtomicInteger totalSuccess = new AtomicInteger(0);

            for (int i = 0; i < 10; i++) {
                Long targetId = (i % 2 == 0) ? actA.getId() : actB.getId();
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        if (reservationService.book(targetId, studentNo).code() == 0) {
                            totalSuccess.incrementAndGet();
                        }
                    } catch (Exception ignored) {
                    } finally {
                        done.countDown();
                    }
                });
            }

            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            assertTrue(done.await(30, TimeUnit.SECONDS));
            pool.shutdownNow();

            long activeCount = reservationMapper.selectCount(
                    new QueryWrapper<Reservation>().eq("student_no", studentNo).in("status", 1, 2));
            assertEquals(1, totalSuccess.get(), "同一学生并发预约两场时间冲突讲座，总共只能成功 1 场");
            assertEquals(1L, activeCount, "数据库中该学生有效预约应只有 1 条");
        } finally {
            cleanup(List.of(actA.getId(), actB.getId()), List.of(studentNo));
        }
    }

    @Test
    void testWaitlistPromotionSkipsLowCreditAndTimeConflictWithReason() {
        String tag = "TW" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        LocalDateTime sameStart = LocalDateTime.now().plusDays(15);
        Activity actA = insertTestActivity("候补顺延主讲座A-" + tag, 1, sameStart);
        Activity actB = insertTestActivity("同时间冲突讲座B-" + tag, 5, sameStart.plusMinutes(30));

        String stuA = tag + "A";
        String stuB = tag + "B"; // 入队100分，随后跌至40分
        String stuC = tag + "C"; // 入队100分，随后报冲突讲座B
        String stuD = tag + "D"; // 入队80分，完全合格
        List<String> students = List.of(stuA, stuB, stuC, stuD);
        insertTestStudent(stuA, 100);
        insertTestStudent(stuB, 100);
        insertTestStudent(stuC, 100);
        insertTestStudent(stuD, 80);

        try {
            assertEquals(0, reservationService.book(actA.getId(), stuA).code());
            assertEquals(0, reservationService.joinWaitlist(actA.getId(), stuB).code());
            assertEquals(0, reservationService.joinWaitlist(actA.getId(), stuC).code());
            assertEquals(0, reservationService.joinWaitlist(actA.getId(), stuD).code());

            // 模拟批次 1 窗口已关闭
            closeBatchImmediately(actA.getId(), 1L);

            // 排队期间状态变化：B 信用分降为 40；C 预约了时间冲突的讲座 B
            Student sb = studentMapper.selectOne(new QueryWrapper<Student>().eq("student_no", stuB));
            sb.setCreditScore(40);
            studentMapper.updateById(sb);
            assertEquals(0, reservationService.book(actB.getId(), stuC).code());

            // A 取消预约 -> 即使 B、C 快照分高于 D，但转正时二次校验不合格，应标记 status=3 + skip_reason 并精准转正 D
            Result<String> cancelRes = reservationService.cancel(actA.getId(), stuA);
            assertEquals(0, cancelRes.code());
            assertTrue(cancelRes.data().contains(stuD), "应跳过不合格候补并精准转正 " + stuD + "，实际：" + cancelRes.data());

            Reservation resD = reservationMapper.selectOne(
                    new QueryWrapper<Reservation>().eq("activity_id", actA.getId()).eq("student_no", stuD));
            assertNotNull(resD);
            assertEquals(1, resD.getStatus());

            Waitlist wlB = waitlistMapper.selectOne(
                    new QueryWrapper<Waitlist>().eq("activity_id", actA.getId()).eq("student_no", stuB));
            Waitlist wlC = waitlistMapper.selectOne(
                    new QueryWrapper<Waitlist>().eq("activity_id", actA.getId()).eq("student_no", stuC));
            Waitlist wlD = waitlistMapper.selectOne(
                    new QueryWrapper<Waitlist>().eq("activity_id", actA.getId()).eq("student_no", stuD));
            assertEquals(3, wlB.getStatus());
            assertTrue(wlB.getSkipReason() != null && wlB.getSkipReason().contains("信用分"));
            assertEquals(3, wlC.getStatus());
            assertTrue(wlC.getSkipReason() != null && wlC.getSkipReason().contains("冲突"));
            assertEquals(1, wlD.getStatus());
            assertEquals(0, activityMapper.selectById(actA.getId()).getRemainingQuota());
        } finally {
            cleanup(List.of(actA.getId(), actB.getId()), students);
        }
    }

    @Test
    void testSameBatchCreditDescendingAndPersistedRandomTieBreak() {
        String tag = "TB" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        Activity act = insertTestActivity("同批次信用与随机排序测试-" + tag, 3, LocalDateTime.now().plusDays(18));

        String h1 = tag + "H1";
        String h2 = tag + "H2";
        String h3 = tag + "H3";
        String w80 = tag + "W80";
        String w100 = tag + "W100";
        String w90A = tag + "W90A";
        String w90B = tag + "W90B";
        List<String> students = List.of(h1, h2, h3, w80, w100, w90A, w90B);
        insertTestStudent(h1, 100);
        insertTestStudent(h2, 100);
        insertTestStudent(h3, 100);
        insertTestStudent(w80, 80);
        insertTestStudent(w100, 100);
        insertTestStudent(w90A, 90);
        insertTestStudent(w90B, 90);

        try {
            // 3 名占座者抢满名额
            assertEquals(0, reservationService.book(act.getId(), h1).code());
            assertEquals(0, reservationService.book(act.getId(), h2).code());
            assertEquals(0, reservationService.book(act.getId(), h3).code());

            // 同一 3 秒窗口内：80、100、90A、90B 全部进入第 1 批次
            Waitlist r80 = reservationService.joinWaitlist(act.getId(), w80).data();
            Waitlist r100 = reservationService.joinWaitlist(act.getId(), w100).data();
            Waitlist r90A = reservationService.joinWaitlist(act.getId(), w90A).data();
            Waitlist r90B = reservationService.joinWaitlist(act.getId(), w90B).data();
            assertEquals(1L, r80.getBatchNo());
            assertEquals(1L, r100.getBatchNo());
            assertEquals(1L, r90A.getBatchNo());
            assertEquals(1L, r90B.getBatchNo());

            // 明确设定两位同分 90 同学的持久化随机值，验证严格按 random_order ASC 顺序转正
            waitlistMapper.update(null, new UpdateWrapper<Waitlist>().eq("id", r90A.getId()).set("random_order", 90000L));
            waitlistMapper.update(null, new UpdateWrapper<Waitlist>().eq("id", r90B.getId()).set("random_order", 10000L));

            // 批次 1 窗口关闭后依次释放 3 个名额
            closeBatchImmediately(act.getId(), 1L);

            Result<String> c1 = reservationService.cancel(act.getId(), h1);
            assertTrue(c1.data().contains(w100), "第 1 席应转正信用分最高的 100 分同学，实际：" + c1.data());

            Result<String> c2 = reservationService.cancel(act.getId(), h2);
            assertTrue(c2.data().contains(w90B), "第 2 席同为 90 分，应按持久化 random_order 更小者转正 w90B，实际：" + c2.data());

            Result<String> c3 = reservationService.cancel(act.getId(), h3);
            assertTrue(c3.data().contains(w90A), "第 3 席应转正另一位 90 分同学 w90A，实际：" + c3.data());

            // 80 分同学仍在排队中
            Waitlist stillWaiting = waitlistMapper.selectById(r80.getId());
            assertEquals(0, stillWaiting.getStatus());
            assertEquals(0, activityMapper.selectById(act.getId()).getRemainingQuota());
        } finally {
            cleanup(List.of(act.getId()), students);
        }
    }

    @Test
    void testCrossBatchPriorityAndUnclosedWindowDeferral() {
        String tag = "TM" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        Activity act = insertTestActivity("跨批次与窗口延迟测试-" + tag, 1, LocalDateTime.now().plusDays(20));

        String holder = tag + "H";
        String batch1Low = tag + "B1";  // 第 1 批，信用分 80
        String batch2High = tag + "B2"; // 第 2 批，信用分 100
        String intruder = tag + "IN";   // 窗口未关闭期间试图直接抢票截胡的路人
        List<String> students = List.of(holder, batch1Low, batch2High, intruder);
        insertTestStudent(holder, 100);
        insertTestStudent(batch1Low, 80);
        insertTestStudent(batch2High, 100);
        insertTestStudent(intruder, 100);

        try {
            assertEquals(0, reservationService.book(act.getId(), holder).code());

            // 1. batch1Low(80分) 加入候补 -> 开启第 1 批（3 秒窗口尚未关闭）
            Waitlist wl1 = reservationService.joinWaitlist(act.getId(), batch1Low).data();
            assertEquals(1L, wl1.getBatchNo());

            // 2. 窗口尚未关闭时 holder 取消预约 -> 暂不立即转正，保留 1 名额在池中，且阻止路人截胡
            Result<String> cancelRes = reservationService.cancel(act.getId(), holder);
            assertEquals(0, cancelRes.code());
            assertTrue(cancelRes.data().contains("窗口"), "未关闭窗口应延迟结算，实际：" + cancelRes.data());
            assertEquals(0, waitlistMapper.selectById(wl1.getId()).getStatus(), "窗口未关闭时第 1 批暂不转正");
            assertEquals(1, activityMapper.selectById(act.getId()).getRemainingQuota());

            Result<Reservation> intruderRes = reservationService.book(act.getId(), intruder);
            assertEquals(1, intruderRes.code(), "存在待结算候补窗口时应阻止路人直接抢票截胡");

            // 3. 关闭第 1 批窗口，让 batch2High(100分) 加入候补 -> 自动进入第 2 批，再关闭第 2 批
            closeBatchImmediately(act.getId(), 1L);
            Waitlist wl2 = reservationService.joinWaitlist(act.getId(), batch2High).data();
            assertEquals(2L, wl2.getBatchNo(), "第 1 批关闭后新入队应进入第 2 批");
            closeBatchImmediately(act.getId(), 2L);

            // 4. 触发定时转正逻辑 -> 即使第 2 批信用分(100)高于第 1 批(80)，仍必须优先转正第 1 批！
            List<String> promoted = reservationService.promoteClosedWaitlist(act.getId());
            assertEquals(List.of(batch1Low), promoted, "跨批次必须保证旧批次(第1批)优先于新批次(第2批)");
            assertEquals(1, waitlistMapper.selectById(wl1.getId()).getStatus());
            assertEquals(0, waitlistMapper.selectById(wl2.getId()).getStatus());
            assertEquals(0, activityMapper.selectById(act.getId()).getRemainingQuota());
        } finally {
            cleanup(List.of(act.getId()), students);
        }
    }

    @FunctionalInterface
    private interface BoolSupplier {
        boolean run();
    }

    private int runConcurrent(int threads, BoolSupplier action) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger success = new AtomicInteger(0);

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    if (action.run()) {
                        success.incrementAndGet();
                    }
                } catch (Exception ignored) {
                } finally {
                    done.countDown();
                }
            });
        }

        assertTrue(ready.await(10, TimeUnit.SECONDS));
        start.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS));
        pool.shutdownNow();
        return success.get();
    }

    private void closeBatchImmediately(Long activityId, Long batchNo) {
        waitlistBatchMapper.update(null, new UpdateWrapper<WaitlistBatch>()
                .eq("activity_id", activityId)
                .eq("batch_no", batchNo)
                .set("closed_at", LocalDateTime.now().minusSeconds(1)));
    }

    private Activity insertTestActivity(String title, int quota, LocalDateTime startTime) {
        Activity a = new Activity();
        a.setTitle(title);
        a.setSpeaker("测试主讲人");
        a.setLocation("测试报告厅");
        a.setTotalQuota(quota);
        a.setRemainingQuota(quota);
        a.setRegisterStart(LocalDateTime.now().minusHours(1));
        a.setRegisterEnd(startTime.minusHours(1));
        a.setStartTime(startTime);
        a.setEndTime(startTime.plusMinutes(90));
        a.setDurationMinutes(90);
        a.setStatus(1);
        a.setVersion(0);
        activityMapper.insert(a);
        return a;
    }

    private void insertTestStudent(String studentNo, int creditScore) {
        Student s = new Student();
        s.setStudentNo(studentNo);
        s.setName("并发测试" + studentNo);
        s.setCollege("软件学院");
        s.setMajorClass("测试班");
        s.setPasswordHash(PasswordUtil.hash("123456"));
        s.setCreditScore(creditScore);
        s.setNoShowCount(0);
        studentMapper.insert(s);
    }

    private void cleanup(List<Long> activityIds, List<String> studentNos) {
        if (!activityIds.isEmpty()) {
            waitlistMapper.delete(new QueryWrapper<Waitlist>().in("activity_id", activityIds));
            waitlistBatchMapper.delete(new QueryWrapper<WaitlistBatch>().in("activity_id", activityIds));
            reservationMapper.delete(new QueryWrapper<Reservation>().in("activity_id", activityIds));
            activityMapper.delete(new QueryWrapper<Activity>().in("id", activityIds));
        }
        if (!studentNos.isEmpty()) {
            studentMapper.delete(new QueryWrapper<Student>().in("student_no", studentNos));
        }
    }
}
