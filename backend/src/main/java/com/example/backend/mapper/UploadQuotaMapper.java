package com.example.backend.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface UploadQuotaMapper {
    @Insert("""
            INSERT INTO upload_quota (user_id, used_bytes) VALUES (#{userId}, 0)
            ON DUPLICATE KEY UPDATE user_id = user_id
            """)
    int ensureAccount(@Param("userId") Long userId);

    /** 单条条件更新完成检查与预占，并发请求由数据库行锁串行裁决。 */
    @Update("""
            UPDATE upload_quota
            SET used_bytes = used_bytes + #{sizeBytes}, updated_at = #{now}
            WHERE user_id = #{userId} AND used_bytes + #{sizeBytes} <= #{limitBytes}
            """)
    int reserve(
            @Param("userId") Long userId,
            @Param("sizeBytes") long sizeBytes,
            @Param("limitBytes") long limitBytes,
            @Param("now") LocalDateTime now
    );

    @Update("""
            UPDATE upload_quota
            SET used_bytes = used_bytes - #{sizeBytes}, updated_at = #{now}
            WHERE user_id = #{userId} AND used_bytes >= #{sizeBytes}
            """)
    int release(
            @Param("userId") Long userId,
            @Param("sizeBytes") long sizeBytes,
            @Param("now") LocalDateTime now
    );

    @Select("SELECT used_bytes FROM upload_quota WHERE user_id = #{userId}")
    Long selectUsedBytes(@Param("userId") Long userId);
}
