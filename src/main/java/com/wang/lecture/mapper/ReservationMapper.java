package com.wang.lecture.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wang.lecture.entity.Reservation;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ReservationMapper extends BaseMapper<Reservation> {
}
