package com.example.backend.mapper;

import lombok.Data;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface TeaRecommendFeedbackMapper {
    @Data
    class FeedbackRow {
        private Long teaId;
        private Integer feedback;
    }

    @Select("SELECT enabled FROM tea WHERE id=#{teaId} FOR SHARE")
    Integer findTeaEnabledForShare(@Param("teaId") Long teaId);

    @Insert("""
            INSERT INTO user_tea_recommend_feedback(user_id,tea_id,feedback)
            VALUES(#{userId},#{teaId},#{feedback})
            ON DUPLICATE KEY UPDATE feedback=#{feedback}
            """)
    int saveFeedback(@Param("userId") Long userId, @Param("teaId") Long teaId,
                     @Param("feedback") Integer feedback);

    @Delete("DELETE FROM user_tea_recommend_feedback WHERE user_id=#{userId} AND tea_id=#{teaId}")
    int deleteFeedback(@Param("userId") Long userId, @Param("teaId") Long teaId);

    @Delete("DELETE FROM user_tea_recommend_feedback WHERE tea_id=#{teaId}")
    int deleteByTeaId(@Param("teaId") Long teaId);

    @Select("""
            SELECT EXISTS(SELECT 1 FROM user_tea_recommend_feedback f
                          JOIN tea t ON t.id=f.tea_id WHERE f.user_id=#{userId} AND t.enabled=1)
            """)
    boolean hasFeedback(@Param("userId") Long userId);

    @Select("""
            SELECT f.tea_id FROM user_tea_recommend_feedback f
            JOIN tea t ON t.id=f.tea_id
            WHERE f.user_id=#{userId} AND f.feedback=-1 AND t.enabled=1
            """)
    List<Long> findDislikedTeaIds(@Param("userId") Long userId);

    @Select("""
            <script>
            SELECT tea_id AS teaId, feedback FROM user_tea_recommend_feedback
            WHERE user_id=#{userId} AND tea_id IN
            <foreach collection="teaIds" item="teaId" open="(" separator="," close=")">#{teaId}</foreach>
            </script>
            """)
    List<FeedbackRow> findFeedback(@Param("userId") Long userId, @Param("teaIds") List<Long> teaIds);
}
