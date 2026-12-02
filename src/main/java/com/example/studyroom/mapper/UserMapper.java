package com.example.studyroom.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.studyroom.entity.User;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户 Mapper，常规 CRUD 由 BaseMapper 提供
 */
@Mapper
public interface UserMapper extends BaseMapper<User> {
}
