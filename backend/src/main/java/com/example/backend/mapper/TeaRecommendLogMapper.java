package com.example.backend.mapper;

import com.example.backend.entity.TeaRecommendLog;
import org.apache.ibatis.annotations.*;

@Mapper
public interface TeaRecommendLogMapper {
    /** 重复推荐只更新最后推荐时间。 */
    @Insert("""
        INSERT INTO tea_recommend_log
        (user_id, tea_id, tea_name_snapshot, category_snapshot,
         province_code, province_name, city_code, city_name,
         location_source, recommend_date, personalized, climate_tag,
         algorithm_version, first_recommended_at, last_recommended_at)
        VALUES
        (#{log.userId}, #{log.teaId}, #{log.teaNameSnapshot}, #{log.categorySnapshot},
         #{log.provinceCode}, #{log.provinceName}, #{log.cityCode}, #{log.cityName},
         #{log.locationSource}, #{log.recommendDate}, #{log.personalized}, #{log.climateTag},
         #{log.algorithmVersion}, #{log.firstRecommendedAt}, #{log.lastRecommendedAt})
        ON DUPLICATE KEY UPDATE
            last_recommended_at = GREATEST(last_recommended_at, #{log.lastRecommendedAt})
        """)
    int upsert(@Param("log") TeaRecommendLog log);

    @Select("""
        SELECT id FROM tea_recommend_log
        WHERE user_id = #{log.userId}
          AND tea_id = #{log.teaId}
          AND recommend_date = #{log.recommendDate}
          AND province_code = #{log.provinceCode}
          AND city_code = #{log.cityCode}
        """)
    Long findLogId(@Param("log") TeaRecommendLog log);
}
