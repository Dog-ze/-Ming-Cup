package com.example.backend.mapper;

import com.example.backend.entity.TeaFavoriteLog;
import org.apache.ibatis.annotations.*;
import java.time.LocalDateTime;

public interface TeaFavoriteLogMapper {
    @Insert("""
            INSERT INTO tea_favorite_log
            (user_id, tea_id, tea_name_snapshot, category_snapshot, province_code, province_name,
             city_code, city_name, location_source, action, operation_source, recommend_log_id, attributed_at, created_at)
            VALUES (#{userId}, #{teaId}, #{teaNameSnapshot}, #{categorySnapshot}, #{provinceCode}, #{provinceName},
             #{cityCode}, #{cityName}, #{locationSource}, #{action}, #{operationSource}, #{recommendLogId},
             #{attributedAt}, #{createdAt})
            """)
    int insert(TeaFavoriteLog log);

    @Select("""
            SELECT last_recommended_at FROM tea_recommend_log
            WHERE id=#{id} AND user_id=#{userId} AND tea_id=#{teaId}
              AND province_code=#{provinceCode} AND city_code=#{cityCode}
              AND last_recommended_at BETWEEN DATE_SUB(#{now}, INTERVAL 24 HOUR) AND #{now}
            FOR SHARE
            """)
    LocalDateTime findValidRecommendation(@Param("id") Long id, @Param("userId") Long userId,
                                          @Param("teaId") Long teaId, @Param("provinceCode") String provinceCode,
                                          @Param("cityCode") String cityCode, @Param("now") LocalDateTime now);

    @Select("""
            SELECT tea_name_snapshot AS teaNameSnapshot, category_snapshot AS categorySnapshot
            FROM tea_favorite_log WHERE user_id=#{userId} AND tea_id=#{teaId}
            ORDER BY id DESC LIMIT 1
            """)
    TeaFavoriteLog findLastTeaSnapshot(@Param("userId") Long userId, @Param("teaId") Long teaId);
}
