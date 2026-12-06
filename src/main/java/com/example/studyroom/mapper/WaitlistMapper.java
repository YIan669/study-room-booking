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

    /**
     * CAS 标记候补超时放弃
     * 只对 status=0 生效：如果同一时刻递补或退出抢先改了状态，这里影响行数为 0，
     * 由对方的结果说了算 —— 三方竞争靠这一条 WHERE 分出胜负，不需要额外加锁
     */
    @Update("UPDATE waitlist SET status = 4, fail_reason = #{reason}, active_flag = NULL " +
            "WHERE id = #{id} AND status = 0")
    int casExpire(@Param("id") Long id, @Param("reason") String reason);

    /**
     * 兜底扫描：取出所有仍在排队的候补
     * 不在这里按时间过滤 —— 时段开始时间在 Slot 枚举里，SQL 里再写一份必然与代码脱节；
     * 排队中的记录天然只有个位数到几十条，全量取出后在 Java 里判断更可靠
     */
    @Select("SELECT * FROM waitlist WHERE status = 0 ORDER BY id ASC LIMIT #{limit}")
    List<Waitlist> selectQueuing(@Param("limit") int limit);
}
