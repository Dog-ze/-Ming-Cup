package com.example.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.backend.entity.TeaRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface TeaRecordMapper extends BaseMapper<TeaRecord> {
    // 仅取本人最近修改的50条有效评分，同一种茶采用最新评分。
    String AI_RATING_CTE = """
            WITH ai_recent_ratings AS (
                SELECT id, TRIM(tea_name) AS tea_name, category, rating, updated_at
                FROM tea_record
                WHERE user_id=#{userId} AND rating BETWEEN 1 AND 5
                ORDER BY updated_at DESC, id DESC LIMIT 50
            ), ai_ranked_ratings AS (
                SELECT *, ROW_NUMBER() OVER (
                    PARTITION BY BINARY tea_name, BINARY category
                    ORDER BY updated_at DESC, id DESC
                ) AS rn FROM ai_recent_ratings
            ), ai_latest_ratings AS (
                SELECT tea_name, category, rating FROM ai_ranked_ratings WHERE rn=1
            )
            """;

    @Select(AI_RATING_CTE + "SELECT tea_name, category, rating FROM ai_latest_ratings")
    List<TeaRecord> findLatestRatingsForAi(@Param("userId") Long userId);

    // 必须同时按 user_id 限定，不能只拿 operation_id 跨用户取记录。
    @Select("""
            SELECT *
            FROM tea_record
            WHERE user_id = #{userId} AND operation_id = #{operationId}
            LIMIT 1
            """)
    TeaRecord selectByUserIdAndOperationId(
            @Param("userId") Long userId,
            @Param("operationId") String operationId
    );

    /** 编辑、替换、移除图片和删除记录必须在同一事务先锁住记录，防止并发编辑丢引用。 */
    @Select("""
            SELECT * FROM tea_record
            WHERE id = #{id} AND user_id = #{userId}
            FOR UPDATE
            """)
    TeaRecord selectOwnedByIdForUpdate(
            @Param("userId") Long userId,
            @Param("id") Long id
    );
}
