package com.wang.lecture.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wang.lecture.entity.Waitlist;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface WaitlistMapper extends BaseMapper<Waitlist> {

    /**
     * 查询某讲座已关闭候补批次中优先级最高的一条排队记录：
     * 批次优先（batch_no ASC）-> 同批次信用分快照降序（credit_score_snapshot DESC）
     * -> 同分持久化随机排序（random_order ASC）-> id ASC 兜底。
     */
    @Select("""
            SELECT w.id, w.activity_id, w.student_no, w.batch_no,
                   w.credit_score_snapshot, w.random_order, w.status,
                   w.skip_reason, w.created_at, w.updated_at
            FROM waitlist w
            INNER JOIN waitlist_batch b
                ON b.activity_id = w.activity_id AND b.batch_no = w.batch_no
            WHERE w.activity_id = #{activityId}
              AND w.status = 0
              AND b.closed_at <= #{now}
            ORDER BY w.batch_no ASC,
                     w.credit_score_snapshot DESC,
                     w.random_order ASC,
                     w.id ASC
            LIMIT 1
            """)
    Waitlist selectTopClosedCandidate(@Param("activityId") Long activityId, @Param("now") LocalDateTime now);

    /**
     * 查找当前有剩余名额且存在排队中候补的讲座 ID（用于启动恢复或定时扫描）。
     */
    @Select("""
            SELECT DISTINCT w.activity_id
            FROM waitlist w
            INNER JOIN activity a ON a.id = w.activity_id
            WHERE w.status = 0
              AND a.status IN (1, 2)
              AND a.remaining_quota > 0
            """)
    List<Long> selectActivityIdsWithPendingWaitlistAndQuota();
}