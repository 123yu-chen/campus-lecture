package com.wang.lecture.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("waitlist")
public class Waitlist {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long activityId;
    private String studentNo;
    private Long batchNo;
    private Integer creditScoreSnapshot;
    private Long randomOrder;
    private Integer status;
    private String skipReason;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getActivityId() {
        return activityId;
    }

    public void setActivityId(Long activityId) {
        this.activityId = activityId;
    }

    public String getStudentNo() {
        return studentNo;
    }

    public void setStudentNo(String studentNo) {
        this.studentNo = studentNo;
    }

    public Long getBatchNo() {
        return batchNo;
    }

    public void setBatchNo(Long batchNo) {
        this.batchNo = batchNo;
    }

    public Integer getCreditScoreSnapshot() {
        return creditScoreSnapshot;
    }

    public void setCreditScoreSnapshot(Integer creditScoreSnapshot) {
        this.creditScoreSnapshot = creditScoreSnapshot;
    }

    public Long getRandomOrder() {
        return randomOrder;
    }

    public void setRandomOrder(Long randomOrder) {
        this.randomOrder = randomOrder;
    }

    public Integer getStatus() {
        return status;
    }

    public void setStatus(Integer status) {
        this.status = status;
    }

    public String getSkipReason() {
        return skipReason;
    }

    public void setSkipReason(String skipReason) {
        this.skipReason = skipReason;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}