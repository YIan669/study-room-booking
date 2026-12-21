package com.example.studyroom.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.studyroom.entity.Seat;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 座位 Mapper
 */
@Mapper
public interface SeatMapper extends BaseMapper<Seat> {

    /**
     * 条件删除：只有「没有活跃预约、也没有活跃候补」时才真的删
     * 检查与删除在同一条 SQL 里完成，由数据库保证语句级原子性，
     * 取代原来「先 selectCount 再 deleteById」的 check-then-act：
     * 那样两步之间可能刚好插进来一条预约，删完就多出一条指向不存在座位的脏预约。
     *
     * @return 影响行数；0 表示座位不存在，或仍有活跃预约/候补
     */
    @Delete("DELETE FROM seat WHERE id = #{id} " +
            "AND NOT EXISTS (SELECT 1 FROM reservation r WHERE r.seat_id = #{id} AND r.active_flag = 1) " +
            "AND NOT EXISTS (SELECT 1 FROM waitlist w WHERE w.seat_id = #{id} AND w.active_flag = 1)")
    int deleteIfIdle(@Param("id") Long id);
}
