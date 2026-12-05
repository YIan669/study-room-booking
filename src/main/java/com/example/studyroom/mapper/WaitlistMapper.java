package com.example.studyroom.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.studyroom.entity.Waitlist;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.util.List;

/**
 * 候补 Mapper
 */
@Mapper
public interface WaitlistMapper extends BaseMapper<Waitlist> {

    /**
     * 按排队时间取候选队列（FCFS）
     * 这里不加锁，只用来确定尝试顺序；真正的抢占靠后面按 id 加锁 + CAS
     */
    @Select("SELECT * FROM waitlist WHERE seat_id = #{seatId} AND reserve_date = #{date} " +
            "AND slot_code = #{slotCode} AND status = 0 " +
            "ORDER BY create_time ASC, id ASC LIMIT #{limit}")
    List<Waitlist> pickCandidates(@Param("seatId") Long seatId,
                                  @Param("date") LocalDate date,
                                  @Param("slotCode") String slotCode,
                                  @Param("limit") int limit);

    /**
     * 对单条候补加行锁，串行化同一候补记录的多次递补尝试
     * SKIP LOCKED 避免并发递补互相阻塞（MySQL 8 支持）
     */
    @Select("SELECT * FROM waitlist WHERE id = #{id} AND status = 0 FOR UPDATE SKIP LOCKED")
    Waitlist lockById(@Param("id") Long id);

    /**
     * CAS 标记已递补：影响行数 1 才代表本次抢到该候补名额
     * 同时把 active_flag 置 NULL 释放唯一键 —— 该用户将来还能再排同一座位同一时段
     */
    @Update("UPDATE waitlist SET status = 1, active_flag = NULL WHERE id = #{id} AND status = 0")
    int casPromote(@Param("id") Long id);

    /** CAS 标记递补失败，附原因便于排查；同样释放唯一键 */
    @Update("UPDATE waitlist SET status = 3, fail_reason = #{reason}, active_flag = NULL " +
            "WHERE id = #{id} AND status = 0")
    int casFail(@Param("id") Long id, @Param("reason") String reason);

    /** 用户主动退出候补；退出即释放唯一键，可立即重新排队 */
    @Update("UPDATE waitlist SET status = 2, active_flag = NULL " +
            "WHERE id = #{id} AND user_id = #{userId} AND status = 0")
    int casCancel(@Param("id") Long id, @Param("userId") Long userId);
}
