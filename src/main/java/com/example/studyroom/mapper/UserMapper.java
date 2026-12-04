package com.example.studyroom.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.studyroom.entity.User;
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
}
