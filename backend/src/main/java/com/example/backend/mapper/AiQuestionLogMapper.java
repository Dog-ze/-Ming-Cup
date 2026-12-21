package com.example.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.backend.entity.AiQuestionLog;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AiQuestionLogMapper extends BaseMapper<AiQuestionLog> {
    @Insert("""
            INSERT INTO ai_question_log (user_id, request_id, status, retry_count, created_at, updated_at)
            VALUES (#{userId}, #{requestId}, #{status}, #{retryCount}, #{createdAt}, #{updatedAt})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id", timeout = 2)
    int createLog(AiQuestionLog log);

    @Update("""
            UPDATE ai_question_log SET retry_count = 1, retry_stage = #{stage}, retry_reason = #{reason},
                retry_elapsed_ms = #{elapsed}, retry_delay_ms = #{delay}
            WHERE id = #{id} AND status = 'PROCESSING' AND retry_reason IS NULL
            """)
    @Options(timeout = 2)
    int recordRetry(@Param("id") Long id, @Param("stage") String stage, @Param("reason") String reason,
                    @Param("elapsed") long elapsed, @Param("delay") int delay);

    /** 最终更新同时补齐分类字段，且不允许覆盖已经结束的记录。 */
    @Update("""
            UPDATE ai_question_log
            SET scope = #{scope,jdbcType=VARCHAR}, intent = #{intent,jdbcType=VARCHAR},
                tea_name = #{teaName,jdbcType=VARCHAR}, status = #{status}, retry_count = #{retryCount},
                duration_ms = #{durationMs,jdbcType=BIGINT}, error_stage = #{errorStage,jdbcType=VARCHAR},
                error_code = #{errorCode,jdbcType=VARCHAR}, updated_at = #{updatedAt}
            WHERE id = #{id} AND status = 'PROCESSING'
            """)
    @Options(timeout = 2)
    int updateProgress(AiQuestionLog log);
}
