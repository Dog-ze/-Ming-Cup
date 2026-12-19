package com.example.backend.mapper;

import lombok.Data;
import org.apache.ibatis.annotations.*;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface TeaFavoriteMapper {
    @Select("SELECT id, name, category, enabled FROM tea WHERE id = #{teaId} FOR SHARE")
    TeaSnapshot findTeaSnapshotForShare(@Param("teaId") Long teaId);

    @Insert("""
            INSERT INTO user_tea_favorite (user_id, tea_id, status) VALUES (#{userId}, #{teaId}, 0)
            ON DUPLICATE KEY UPDATE id = id
            """)
    int ensureFavoriteRow(@Param("userId") Long userId, @Param("teaId") Long teaId);

    @Update("""
            UPDATE user_tea_favorite SET status = 1, favorited_at = CURRENT_TIMESTAMP(3)
            WHERE user_id = #{userId} AND tea_id = #{teaId} AND status = 0
            """)
    int activateFavorite(@Param("userId") Long userId, @Param("teaId") Long teaId);

    @Update("""
            UPDATE user_tea_favorite SET status = 0
            WHERE user_id = #{userId} AND tea_id = #{teaId} AND status = 1
            """)
    int removeFavorite(@Param("userId") Long userId, @Param("teaId") Long teaId);

    String ACTIVE = """
             FROM user_tea_favorite f JOIN tea t ON t.id = f.tea_id
             WHERE f.user_id = #{userId} AND f.status = 1 AND t.enabled = 1
            """;

    @Select("<script>SELECT f.tea_id " + ACTIVE + """
            AND f.tea_id IN
            <foreach collection="teaIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<Long> findFavoriteTeaIds(@Param("userId") Long userId, @Param("teaIds") List<Long> teaIds);

    @Select("SELECT COUNT(*) " + ACTIVE)
    long countFavorites(@Param("userId") Long userId);

    @Select("""
            SELECT t.id AS teaId, t.name, t.category, t.image_url AS imageUrl,
                   t.flavor_tags AS flavorTags, t.caffeine, t.brew_temp AS brewTemp,
                   t.brew_time AS brewTime, f.favorited_at AS favoritedAt
            """ + ACTIVE + " ORDER BY f.favorited_at DESC, f.id DESC LIMIT #{pageSize} OFFSET #{offset}")
    List<FavoriteRow> findFavorites(@Param("userId") Long userId, @Param("offset") long offset,
                                    @Param("pageSize") int pageSize);

    @Data
    class TeaSnapshot {
        private Long id;
        private String name;
        private String category;
        private Integer enabled;
    }

    @Data
    class FavoriteRow {
        private Long teaId;
        private String name;
        private String category;
        private String imageUrl;
        private String flavorTags;
        private String caffeine;
        private Integer brewTemp;
        private Integer brewTime;
        private LocalDateTime favoritedAt;
    }
}
