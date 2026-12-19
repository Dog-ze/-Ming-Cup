package com.example.backend.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 仅统计模块读写，调用方必须使用当前登录身份。 */
public interface AnalyticsPreferenceMapper {
    @Select("SELECT EXISTS(SELECT 1 FROM `user` WHERE id = #{userId} AND analytics_enabled = 1)")
    boolean isEnabled(@Param("userId") long userId);

    /** 在写入统计的事务中重新检查开关，协调关闭开关的并发请求。 */
    @Select("SELECT analytics_enabled FROM `user` WHERE id = #{userId} FOR UPDATE")
    Integer lockEnabled(@Param("userId") long userId);

    @Update("UPDATE `user` SET analytics_enabled = #{enabled} WHERE id = #{userId}")
    int setEnabled(@Param("userId") long userId, @Param("enabled") boolean enabled);
}
