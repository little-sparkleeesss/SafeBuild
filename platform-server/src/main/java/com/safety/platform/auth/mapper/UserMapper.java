package com.safety.platform.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.safety.platform.auth.UserEntity;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface UserMapper extends BaseMapper<UserEntity> {
}
