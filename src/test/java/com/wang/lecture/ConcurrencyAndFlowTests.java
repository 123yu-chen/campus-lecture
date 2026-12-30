package com.wang.lecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wang.lecture.common.PasswordUtil;
import com.wang.lecture.common.Result;
import com.wang.lecture.entity.Activity;
import com.wang.lecture.entity.Reservation;
import com.wang.lecture.entity.Student;
import com.wang.lecture.entity.Waitlist;
import com.wang.lecture.mapper.ActivityMapper;
import com.wang.lecture.mapper.ReservationMapper;
import com.wang.lecture.mapper.StudentMapper;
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
                        // 并发冲突异常由事务自动回滚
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
            // 1. 同一学生 20 线程并发抢同一场讲座：必须只成功 1 次
            int bookSuccess = runConcurrent(20, () -> {
                Result<Reservation> res = reservationService.book(act.getId(), studentNo);
                return res.code() == 0;
            });
            Activity afterBook = activityMapper.selectById(act.getId());
            long bookedRows = reservationMapper.selectCount(
                    new QueryWrapper<Reservation>().eq("activity_id", act.getId()).eq("student_no", studentNo).eq("status", 1));
            assertEquals(1, bookSuccess, "同一学生并发重复报名应只成功 1 次");
            assertEquals(4, afterBook.getRemainingQuota(), "余票应只扣减 1 个");
            assertEquals(1L, bookedRows);

            // 2. 同一学生 20 线程并发同时取消同一预约：必须只取消 1 次、名额只退回 1 个
            int cancelSuccess = runConcurrent(20, () -> {
                Result<String> res = reservationService.cancel(act.getId(), studentNo);
                return res.code() == 0;
            });
            Activity afterCancel = activityMapper.selectById(act.getId());
            assertEquals(1, cancelSuccess, "同一预约并发重复取消应只成功 1 次");
            assertEquals(5, afterCancel.getRemainingQuota(), "名额应精准退回至 5，绝不重复释放");
        } finally {
            cleanup(List.of(act.getId()), List.of(studentNo));
        }
    }

    @Test
    void testWaitlistPromotionSkipsLowCreditAndTimeConflict() {
        String tag = "TW" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        LocalDateTime sameStart = LocalDateTime.now().plusDays(15);
        Activity actA = insertTestActivity("候补顺延主讲座A-" + tag, 1, sameStart);
        Activity actB = insertTestActivity("同时间冲突讲座B-" + tag, 5, sameStart.plusMinutes(30));

        String stuA = tag + "A";
        String stuB = tag + "B"; // 排第1，但后续信用分跌至40
        String stuC = tag + "C"; // 排第2，但后续报了同期冲突讲座B
        String stuD = tag + "D"; // 排第3，完全合格
        List<String> students = List.of(stuA, stuB, stuC, stuD);
        students.forEach(no -> insertTestStudent(no, 100));

        try {
            // A 抢占讲座 A 唯一名额
            assertEquals(0, reservationService.book(actA.getId(), stuA).code());
            // B、C、D 按顺序加入讲座 A 候补
            assertEquals(0, reservationService.joinWaitlist(actA.getId(), stuB).code());
            assertEquals(0, reservationService.joinWaitlist(actA.getId(), stuC).code());
            assertEquals(0, reservationService.joinWaitlist(actA.getId(), stuD).code());

            // 模拟排队期间状态变化：B 信用分降为 40；C 预约了时间重叠的讲座 B
            Student sb = studentMapper.selectOne(new QueryWrapper<Student>().eq("student_no", stuB));
            sb.setCreditScore(40);
            studentMapper.updateById(sb);
            assertEquals(0, reservationService.book(actB.getId(), stuC).code());

            // A 取消预约 -> 应跳过 B（信用分不足）与 C（时间冲突），精准转正 D
            Result<String> cancelRes = reservationService.cancel(actA.getId(), stuA);
            assertEquals(0, cancelRes.code());
            assertTrue(cancelRes.data().contains(stuD), "应跳过不合格候补并精准转正给 " + stuD + "，实际：" + cancelRes.data());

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
            assertEquals(2, wlB.getStatus());
            assertEquals(2, wlC.getStatus());
            assertEquals(1, wlD.getStatus());

            assertEquals(0, activityMapper.selectById(actA.getId()).getRemainingQuota());
        } finally {
            cleanup(List.of(actA.getId(), actB.getId()), students);
        }
    }

    @Test
    void testWaitlistPrioritizesHigherCreditScoreAndRandomizesTie() {
        String tag = "TP" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        Activity act = insertTestActivity("信用优先与同分随机测试-" + tag, 1, LocalDateTime.now().plusDays(18));

        String holder = tag + "H";
        String lowCreditFirst = tag + "L";  // 先加入候补，但信用分 80
        String highCreditLater = tag + "G"; // 后加入候补，但信用分 100
        String tieA = tag + "1";            // 同为 80 分候补 A
        String tieB = tag + "2";            // 同为 80 分候补 B
        List<String> students = List.of(holder, lowCreditFirst, highCreditLater, tieA, tieB);
        insertTestStudent(holder, 100);
        insertTestStudent(lowCreditFirst, 80);
        insertTestStudent(highCreditLater, 100);
        insertTestStudent(tieA, 80);
        insertTestStudent(tieB, 80);

        try {
            // 1. 演示“高信用分优先”：即使 lowCreditFirst(80分) 先入队，也必须优先转正后入队的 highCreditLater(100分)
            assertEquals(0, reservationService.book(act.getId(), holder).code());
            assertEquals(0, reservationService.joinWaitlist(act.getId(), lowCreditFirst).code());
            assertEquals(0, reservationService.joinWaitlist(act.getId(), highCreditLater).code());

            Result<String> firstCancel = reservationService.cancel(act.getId(), holder);
            assertEquals(0, firstCancel.code());
            assertTrue(firstCancel.data().contains(highCreditLater),
                    "应优先转正信用分更高的 " + highCreditLater + "，实际：" + firstCancel.data());

            // 2. 演示“同分随机抽签”：现在队列中剩余 lowCreditFirst(80)、再加入 tieA(80) 与 tieB(80)，三者同为 80 分
            assertEquals(0, reservationService.joinWaitlist(act.getId(), tieA).code());
            assertEquals(0, reservationService.joinWaitlist(act.getId(), tieB).code());

            Result<String> secondCancel = reservationService.cancel(act.getId(), highCreditLater);
            assertEquals(0, secondCancel.code());
            List<String> sameScorePool = List.of(lowCreditFirst, tieA, tieB);
            boolean pickedFromPool = sameScorePool.stream().anyMatch(no -> secondCancel.data().contains(no));
            assertTrue(pickedFromPool, "同分候补应从 80 分候选池中随机转正一人，实际：" + secondCancel.data());

            long activeReservations = reservationMapper.selectCount(
                    new QueryWrapper<Reservation>().eq("activity_id", act.getId()).eq("status", 1));
            long remainingWaitlist = waitlistMapper.selectCount(
                    new QueryWrapper<Waitlist>().eq("activity_id", act.getId()).eq("status", 0));
            assertEquals(1L, activeReservations, "全过程应始终只有 1 条有效正式预约");
            assertEquals(2L, remainingWaitlist, "3 名同分候补转正 1 人后应剩 2 人继续排队");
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
                    // 并发冲突回滚计为失败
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
            reservationMapper.delete(new QueryWrapper<Reservation>().in("activity_id", activityIds));
            activityMapper.delete(new QueryWrapper<Activity>().in("id", activityIds));
        }
        if (!studentNos.isEmpty()) {
            studentMapper.delete(new QueryWrapper<Student>().in("student_no", studentNos));
        }
    }
}
