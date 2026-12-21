package com.example.studyroom.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.studyroom.entity.User;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 用户 Mapper，常规 CRUD 由 BaseMapper 提供
 */
@Mapper
public interface UserMapper extends BaseMapper<User> {

    /**
     * 锁定用户行，串行化同一用户的写操作
     * 作为取消事务里的第一条 SQL：锁定读是当前读、不建立快照，
     * 后续配额 COUNT 才能读到其他事务刚提交的取消记录
     * @return 用户 id，用户不存在时返回 null
     */
    @Select("SELECT id FROM `user` WHERE id = #{userId} FOR UPDATE")
    Long lockById(@Param("userId") Long userId);

    /**
     * 条件删除：没有活跃预约、也没有活跃候补时才删除
     * 与 SeatMapper.deleteIfIdle 同理，把「检查 + 删除」压进一条 SQL，
     * 避免两步之间用户刚好预约成功、删完留下孤儿预约。
     * 历史预约不在这里处理：它们只是带 user_id 的流水，删号后仍可用于统计。
     *
     * @return 影响行数；0 表示用户不存在，或仍有活跃预约/候补
     */
    @Delete("DELETE FROM `user` WHERE id = #{id} " +
            "AND NOT EXISTS (SELECT 1 FROM reservation r WHERE r.user_id = #{id} AND r.active_flag = 1) " +
            "AND NOT EXISTS (SELECT 1 FROM waitlist w WHERE w.user_id = #{id} AND w.active_flag = 1)")
    int deleteIfIdle(@Param("id") Long id);
}
