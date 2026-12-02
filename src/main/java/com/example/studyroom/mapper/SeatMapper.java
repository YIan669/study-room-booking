package com.example.studyroom.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.studyroom.entity.Seat;
import org.apache.ibatis.annotations.Mapper;

/**
 * 座位 Mapper
 */
@Mapper
public interface SeatMapper extends BaseMapper<Seat> {
}
