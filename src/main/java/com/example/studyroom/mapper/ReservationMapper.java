package com.example.studyroom.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.studyroom.entity.Reservation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 预约 Mapper
 * 所有状态流转都用「带前置状态的 UPDATE」实现 CAS，
 * 靠影响行数判断是否抢到，杜绝读-改-写之间的竞态。
 */
@Mapper
public interface ReservationMapper extends BaseMapper<Reservation> {

    /**
     * 超时释放：只有「待签到且仍占用」的记录能被改成已过期
     * 释放时必须把 active_flag 置 NULL，否则唯一索引仍认为座位被占
     * @return 影响行数，1 表示本次抢到处理权
     */
    @Update("UPDATE reservation SET status = 3, active_flag = NULL " +
            "WHERE id = #{id} AND status = 0 AND active_flag = 1")
    int casExpire(@Param("id") Long id);

    /** 用户取消：待签到或已签到都允许取消，取消即释放座位并记录取消时间 */
    @Update("UPDATE reservation SET status = 2, active_flag = NULL, cancel_time = #{cancelTime}, cancel_by = 0 " +
            "WHERE id = #{id} AND user_id = #{userId} AND status IN (0, 1) AND active_flag = 1")
    int casCancel(@Param("id") Long id, @Param("userId") Long userId,
                  @Param("cancelTime") LocalDateTime cancelTime);

    /**
     * 管理员强制取消：不校验用户与配额，但同样要释放座位并记时间
     * cancel_by = 1 让它与用户主动取消区分开，月度配额统计时被排除
     */
    @Update("UPDATE reservation SET status = 2, active_flag = NULL, cancel_time = #{cancelTime}, cancel_by = 1 " +
            "WHERE id = #{id} AND status IN (0, 1) AND active_flag = 1")
    int casAdminCancel(@Param("id") Long id, @Param("cancelTime") LocalDateTime cancelTime);

    /**
     * 统计某用户在一个自然月内成功取消的预约条数
     * 配额从预约明细派生，不单独存计数：取消记录被清掉，次数自然归零
     * 只数 cancel_by = 0：管理员强制取消不算用户的额度
     */
    @Select("SELECT COUNT(*) FROM reservation WHERE user_id = #{userId} AND status = 2 " +
            "AND cancel_by = 0 AND cancel_time >= #{start} AND cancel_time < #{end}")
    int countCancelled(@Param("userId") Long userId,
                       @Param("start") LocalDateTime start,
                       @Param("end") LocalDateTime end);

    /** 签到：只对待签到记录生效，重复签到影响行数为 0 */
    @Update("UPDATE reservation SET status = 1 " +
            "WHERE id = #{id} AND user_id = #{userId} AND status = 0")
    int casCheckin(@Param("id") Long id, @Param("userId") Long userId);

    /**
     * 兜底扫描：找出已过签到截止时间但仍待签到的记录
     * ZSet 延迟队列只是加速通道，DB 才是事实来源，服务宕机后靠它补齐
     * 截止时间由调用方按业务时区算好传进来，不用数据库的 NOW()：
     * 否则应用与数据库时区不一致时，兜底扫描会比延迟队列早/晚整整几小时
     */
    @Select("SELECT * FROM reservation WHERE status = 0 AND active_flag = 1 " +
            "AND checkin_deadline < #{now} ORDER BY checkin_deadline LIMIT #{limit}")
    List<Reservation> selectExpired(@Param("now") LocalDateTime now,
                                    @Param("limit") int limit);

    /** 查询某天某时段已被占用的座位 id 集合，供前端渲染座位图 */
    @Select("SELECT seat_id FROM reservation WHERE reserve_date = #{date} " +
            "AND slot_code = #{slotCode} AND active_flag = 1")
    List<Long> selectOccupiedSeatIds(@Param("date") LocalDate date,
                                     @Param("slotCode") String slotCode);
}
