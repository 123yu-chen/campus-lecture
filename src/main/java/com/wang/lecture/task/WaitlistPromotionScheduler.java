package com.wang.lecture.task;

import com.wang.lecture.service.ReservationService;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class WaitlistPromotionScheduler {

    private static final Logger log = LoggerFactory.getLogger(WaitlistPromotionScheduler.class);

    private final ReservationService reservationService;

    public WaitlistPromotionScheduler(ReservationService reservationService) {
        this.reservationService = reservationService;
    }

    /**
     * 每秒扫描一次存在待结算候补的讲座：
     * 空闲时集合为空不产生任何 SQL；当 3 秒候补批次窗口关闭且存在空余名额时自动触发转正。
     */
    @Scheduled(fixedDelay = 1000)
    public void processClosedWaitlistBatches() {
        Set<Long> activityIds = reservationService.getPendingPromotionActivitiesSnapshot();
        if (activityIds.isEmpty()) {
            return;
        }
        for (Long activityId : activityIds) {
            try {
                List<String> promoted = reservationService.promoteClosedWaitlist(activityId);
                if (!promoted.isEmpty()) {
                    log.info("Scheduled waitlist promotion for activity {}: promoted={}", activityId, promoted);
                }
            } catch (Exception e) {
                log.error("Failed to process closed waitlist batch for activity {}", activityId, e);
            }
        }
    }
}
