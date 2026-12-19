package com.example.backend.admin.analytics.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface AdminAnalyticsMapper {
    record Filter(
            LocalDate startDate, LocalDate endExclusiveDate,
            LocalDateTime startAt, LocalDateTime endExclusiveAt,
            String provinceCode, String cityCode
    ) {
    }

    record RecSummary(long recommendUsers, long recommendCount, long convertedUsers) {
    }

    record FavSummary(long favoriteUsers, long validFavoriteCount, long cancelFavoriteCount, long cancelUsers) {
    }

    record RecTrendRow(LocalDate date, long recommendUsers, long recommendCount, long convertedUsers) {
    }

    record FavTrendRow(LocalDate date, long favoriteUsers, long validFavoriteCount, long cancelFavoriteCount, long cancelUsers) {
    }

    record RegionRow(
            String provinceCode, String provinceName,
            String cityCode, String cityName,
            long recommendUsers, long recommendCount,
            long favoriteUsers, long validFavoriteCount, long cancelFavoriteCount,
            String topRecommendTeaName, Long topRecommendTeaUsers,
            String topFavoriteTeaName, Long topFavoriteTeaUsers, long cancelUsers
    ) {
    }

    record TeaRow(
            Long teaId, String teaName, String category,
            long recommendUsers, long recommendCount,
            long favoriteUsers, long validFavoriteCount
    ) {
    }

    record CategoryRow(
            String category,
            long recommendUsers, long recommendCount,
            long favoriteUsers, long validFavoriteCount
    ) {
    }

    record ConversionRow(
            Long teaId, String teaName, String category,
            long recommendUsers, long convertedUsers
    ) {
    }

    String R_FILTER = """
            <if test="filter.startDate != null">AND r.recommend_date &gt;= #{filter.startDate}</if>
            <if test="filter.endExclusiveDate != null">AND r.recommend_date &lt; #{filter.endExclusiveDate}</if>
            <if test="filter.provinceCode != null">AND r.province_code = #{filter.provinceCode}</if>
            <if test="filter.cityCode != null">AND r.city_code = #{filter.cityCode}</if>
            """;

    String F_FILTER = """
            <if test="filter.startAt != null">AND f.created_at &gt;= #{filter.startAt}</if>
            <if test="filter.endExclusiveAt != null">AND f.created_at &lt; #{filter.endExclusiveAt}</if>
            <if test="filter.provinceCode != null">AND f.province_code = #{filter.provinceCode}</if>
            <if test="filter.cityCode != null">AND f.city_code = #{filter.cityCode}</if>
            """;

    // 归因按推荐记录关联，不按收藏发生日截断。索引前缀固定为推荐 ID，避免小表统计信息
    // 不准确时优化器选择逐条扫描收藏日志。重复收藏由 DISTINCT 推荐 ID / 用户 ID 去重。
    String ATTRIBUTION_JOIN = """
            LEFT JOIN tea_favorite_log f FORCE INDEX (idx_favorite_recommend)
              ON f.recommend_log_id = r.id AND f.action = 'ADD' AND f.attributed_at IS NOT NULL
             AND f.user_id = r.user_id AND f.tea_id = r.tea_id
             AND f.province_code = r.province_code AND f.city_code = r.city_code
            """;

    @Select("""
            <script>
            SELECT COUNT(DISTINCT r.user_id) AS recommendUsers,
                   COUNT(DISTINCT r.id) AS recommendCount,
                   COUNT(DISTINCT CASE WHEN f.id IS NOT NULL THEN r.user_id END) AS convertedUsers
            FROM tea_recommend_log r
            """ + ATTRIBUTION_JOIN + """
            WHERE 1 = 1 """ + R_FILTER + """
            </script>
            """)
    RecSummary selectRecSummary(@Param("filter") Filter filter);

    @Select("""
            <script>
            SELECT COUNT(DISTINCT CASE WHEN f.action = 'ADD' THEN f.user_id END) AS favoriteUsers,
                   COUNT(CASE WHEN f.action = 'ADD' THEN 1 END) AS validFavoriteCount,
                   COUNT(CASE WHEN f.action = 'REMOVE' THEN 1 END) AS cancelFavoriteCount,
                   COUNT(DISTINCT CASE WHEN f.action = 'REMOVE' THEN f.user_id END) AS cancelUsers
            FROM tea_favorite_log f
            WHERE 1 = 1 """ + F_FILTER + """
            </script>
            """)
    FavSummary selectFavSummary(@Param("filter") Filter filter);

    @Select("""
            <script>
            SELECT r.recommend_date AS `date`,
                   COUNT(DISTINCT r.user_id) AS recommendUsers,
                   COUNT(DISTINCT r.id) AS recommendCount,
                   COUNT(DISTINCT CASE WHEN f.id IS NOT NULL THEN r.user_id END) AS convertedUsers
            FROM tea_recommend_log r
            """ + ATTRIBUTION_JOIN + """
            WHERE 1 = 1 """ + R_FILTER + """
            GROUP BY r.recommend_date
            ORDER BY r.recommend_date
            </script>
            """)
    List<RecTrendRow> selectRecommendTrend(@Param("filter") Filter filter);

    @Select("""
            <script>
            SELECT DATE(f.created_at) AS `date`,
                   COUNT(DISTINCT CASE WHEN f.action = 'ADD' THEN f.user_id END) AS favoriteUsers,
                   COUNT(CASE WHEN f.action = 'ADD' THEN 1 END) AS validFavoriteCount,
                   COUNT(CASE WHEN f.action = 'REMOVE' THEN 1 END) AS cancelFavoriteCount,
                   COUNT(DISTINCT CASE WHEN f.action = 'REMOVE' THEN f.user_id END) AS cancelUsers
            FROM tea_favorite_log f
            WHERE 1 = 1 """ + F_FILTER + """
            GROUP BY DATE(f.created_at)
            ORDER BY DATE(f.created_at)
            </script>
            """)
    List<FavTrendRow> selectFavoriteTrend(@Param("filter") Filter filter);

    String CITY_REGIONS = """
            <script>
            WITH rec AS (
                SELECT r.province_code, MAX(r.province_name) AS province_name,
                       r.city_code, MAX(r.city_name) AS city_name,
                       COUNT(DISTINCT r.user_id) AS recommend_users,
                       COUNT(*) AS recommend_count
                FROM tea_recommend_log r
                WHERE 1 = 1 """ + R_FILTER + """
                GROUP BY r.province_code, r.city_code
            ),
            fav AS (
                SELECT f.province_code, MAX(f.province_name) AS province_name,
                       f.city_code, MAX(f.city_name) AS city_name,
                       COUNT(DISTINCT CASE WHEN f.action = 'ADD' THEN f.user_id END) AS favorite_users,
                       COUNT(CASE WHEN f.action = 'ADD' THEN 1 END) AS valid_favorite_count,
                       COUNT(CASE WHEN f.action = 'REMOVE' THEN 1 END) AS cancel_count,
                       COUNT(DISTINCT CASE WHEN f.action = 'REMOVE' THEN f.user_id END) AS cancel_users
                FROM tea_favorite_log f
                WHERE 1 = 1 """ + F_FILTER + """
                GROUP BY f.province_code, f.city_code
            ),
            region_keys AS (
                SELECT province_code, city_code FROM rec
                UNION
                SELECT province_code, city_code FROM fav
            ),
            stats AS (
                SELECT k.province_code,
                       COALESCE(r.province_name, f.province_name) AS province_name,
                       k.city_code,
                       COALESCE(r.city_name, f.city_name) AS city_name,
                       COALESCE(r.recommend_users, 0) AS recommend_users,
                       COALESCE(r.recommend_count, 0) AS recommend_count,
                       COALESCE(f.favorite_users, 0) AS favorite_users,
                       COALESCE(f.valid_favorite_count, 0) AS valid_favorite_count,
                       COALESCE(f.cancel_count, 0) AS cancel_count,
                       COALESCE(f.cancel_users, 0) AS cancel_users
                FROM region_keys k
                LEFT JOIN rec r ON r.province_code = k.province_code AND r.city_code = k.city_code
                LEFT JOIN fav f ON f.province_code = k.province_code AND f.city_code = k.city_code
            ),
            rec_tea AS (
                SELECT r.province_code, r.city_code, r.tea_id,
                       MAX(CASE WHEN r.snapshot_rank = 1 THEN r.tea_name_snapshot END) AS tea_name,
                       COUNT(DISTINCT r.user_id) AS tea_users
                FROM (
                    SELECT r.province_code, r.city_code, r.tea_id, r.user_id, r.tea_name_snapshot,
                        ROW_NUMBER() OVER (PARTITION BY r.province_code, r.city_code, r.tea_id
                        ORDER BY r.first_recommended_at DESC, r.id DESC) AS snapshot_rank
                    FROM tea_recommend_log r
                    WHERE r.province_code != 'UNKNOWN' AND r.city_code != 'UNKNOWN' """ + R_FILTER + """
                ) r
                GROUP BY r.province_code, r.city_code, r.tea_id
            ),
            fav_tea AS (
                SELECT f.province_code, f.city_code, f.tea_id,
                       MAX(CASE WHEN f.snapshot_rank = 1 THEN f.tea_name_snapshot END) AS tea_name,
                       COUNT(DISTINCT f.user_id) AS tea_users
                FROM (
                    SELECT f.province_code, f.city_code, f.tea_id, f.user_id, f.tea_name_snapshot,
                        ROW_NUMBER() OVER (PARTITION BY f.province_code, f.city_code, f.tea_id
                        ORDER BY f.created_at DESC, f.id DESC) AS snapshot_rank
                    FROM tea_favorite_log f
                    WHERE f.action = 'ADD' AND f.province_code != 'UNKNOWN' AND f.city_code != 'UNKNOWN' """ + F_FILTER + """
                ) f
                GROUP BY f.province_code, f.city_code, f.tea_id
            ),
            top_rec AS (
                SELECT province_code, city_code, tea_name, tea_users
                FROM (
                    SELECT rt.*, ROW_NUMBER() OVER (
                        PARTITION BY rt.province_code, rt.city_code
                        ORDER BY rt.tea_users DESC, rt.tea_id ASC
                    ) AS rn
                    FROM rec_tea rt
                ) ranked
                WHERE rn = 1
            ),
            top_fav AS (
                SELECT province_code, city_code, tea_name, tea_users
                FROM (
                    SELECT ft.*, ROW_NUMBER() OVER (
                        PARTITION BY ft.province_code, ft.city_code
                        ORDER BY ft.tea_users DESC, ft.tea_id ASC
                    ) AS rn
                    FROM fav_tea ft
                ) ranked
                WHERE rn = 1
            )
            SELECT s.province_code AS provinceCode, s.province_name AS provinceName,
                   s.city_code AS cityCode, s.city_name AS cityName,
                   s.recommend_users AS recommendUsers, s.recommend_count AS recommendCount,
                   s.favorite_users AS favoriteUsers, s.valid_favorite_count AS validFavoriteCount,
                   s.cancel_count AS cancelFavoriteCount,
                   tr.tea_name AS topRecommendTeaName, tr.tea_users AS topRecommendTeaUsers,
                   tf.tea_name AS topFavoriteTeaName, tf.tea_users AS topFavoriteTeaUsers,
                   s.cancel_users AS cancelUsers
            FROM stats s
            LEFT JOIN top_rec tr ON tr.province_code = s.province_code AND tr.city_code = s.city_code
            LEFT JOIN top_fav tf ON tf.province_code = s.province_code AND tf.city_code = s.city_code
            </script>
            """;

    @Select(CITY_REGIONS)
    List<RegionRow> selectCityRegionRows(@Param("filter") Filter filter);

    String PROVINCE_REGIONS = """
            <script>
            WITH rec AS (
                SELECT r.province_code, MAX(r.province_name) AS province_name,
                       COUNT(DISTINCT r.user_id) AS recommend_users,
                       COUNT(*) AS recommend_count
                FROM tea_recommend_log r
                WHERE 1 = 1 """ + R_FILTER + """
                GROUP BY r.province_code
            ),
            fav AS (
                SELECT f.province_code, MAX(f.province_name) AS province_name,
                       COUNT(DISTINCT CASE WHEN f.action = 'ADD' THEN f.user_id END) AS favorite_users,
                       COUNT(CASE WHEN f.action = 'ADD' THEN 1 END) AS valid_favorite_count,
                       COUNT(CASE WHEN f.action = 'REMOVE' THEN 1 END) AS cancel_count,
                       COUNT(DISTINCT CASE WHEN f.action = 'REMOVE' THEN f.user_id END) AS cancel_users
                FROM tea_favorite_log f
                WHERE 1 = 1 """ + F_FILTER + """
                GROUP BY f.province_code
            ),
            region_keys AS (
                SELECT province_code FROM rec
                UNION
                SELECT province_code FROM fav
            ),
            stats AS (
                SELECT k.province_code,
                       COALESCE(r.province_name, f.province_name) AS province_name,
                       COALESCE(r.recommend_users, 0) AS recommend_users,
                       COALESCE(r.recommend_count, 0) AS recommend_count,
                       COALESCE(f.favorite_users, 0) AS favorite_users,
                       COALESCE(f.valid_favorite_count, 0) AS valid_favorite_count,
                       COALESCE(f.cancel_count, 0) AS cancel_count,
                       COALESCE(f.cancel_users, 0) AS cancel_users
                FROM region_keys k
                LEFT JOIN rec r ON r.province_code = k.province_code
                LEFT JOIN fav f ON f.province_code = k.province_code
            ),
            rec_tea AS (
                SELECT r.province_code, r.tea_id,
                       MAX(CASE WHEN r.snapshot_rank = 1 THEN r.tea_name_snapshot END) AS tea_name,
                       COUNT(DISTINCT r.user_id) AS tea_users
                FROM (
                    SELECT r.province_code, r.tea_id, r.user_id, r.tea_name_snapshot,
                        ROW_NUMBER() OVER (PARTITION BY r.province_code, r.tea_id
                        ORDER BY r.first_recommended_at DESC, r.id DESC) AS snapshot_rank
                    FROM tea_recommend_log r
                    WHERE r.province_code != 'UNKNOWN' AND r.city_code != 'UNKNOWN' """ + R_FILTER + """
                ) r
                GROUP BY r.province_code, r.tea_id
            ),
            fav_tea AS (
                SELECT f.province_code, f.tea_id,
                       MAX(CASE WHEN f.snapshot_rank = 1 THEN f.tea_name_snapshot END) AS tea_name,
                       COUNT(DISTINCT f.user_id) AS tea_users
                FROM (
                    SELECT f.province_code, f.tea_id, f.user_id, f.tea_name_snapshot,
                        ROW_NUMBER() OVER (PARTITION BY f.province_code, f.tea_id
                        ORDER BY f.created_at DESC, f.id DESC) AS snapshot_rank
                    FROM tea_favorite_log f
                    WHERE f.action = 'ADD' AND f.province_code != 'UNKNOWN' AND f.city_code != 'UNKNOWN' """ + F_FILTER + """
                ) f
                GROUP BY f.province_code, f.tea_id
            ),
            top_rec AS (
                SELECT province_code, tea_name, tea_users
                FROM (
                    SELECT rt.*, ROW_NUMBER() OVER (
                        PARTITION BY rt.province_code
                        ORDER BY rt.tea_users DESC, rt.tea_id ASC
                    ) AS rn
                    FROM rec_tea rt
                ) ranked
                WHERE rn = 1
            ),
            top_fav AS (
                SELECT province_code, tea_name, tea_users
                FROM (
                    SELECT ft.*, ROW_NUMBER() OVER (
                        PARTITION BY ft.province_code
                        ORDER BY ft.tea_users DESC, ft.tea_id ASC
                    ) AS rn
                    FROM fav_tea ft
                ) ranked
                WHERE rn = 1
            )
            SELECT s.province_code AS provinceCode, s.province_name AS provinceName,
                   NULL AS cityCode, NULL AS cityName,
                   s.recommend_users AS recommendUsers, s.recommend_count AS recommendCount,
                   s.favorite_users AS favoriteUsers, s.valid_favorite_count AS validFavoriteCount,
                   s.cancel_count AS cancelFavoriteCount,
                   tr.tea_name AS topRecommendTeaName, tr.tea_users AS topRecommendTeaUsers,
                   tf.tea_name AS topFavoriteTeaName, tf.tea_users AS topFavoriteTeaUsers,
                   s.cancel_users AS cancelUsers
            FROM stats s
            LEFT JOIN top_rec tr ON tr.province_code = s.province_code
            LEFT JOIN top_fav tf ON tf.province_code = s.province_code
            </script>
            """;

    @Select(PROVINCE_REGIONS)
    List<RegionRow> selectProvinceRegionRows(@Param("filter") Filter filter);

    String TEA_RANKING = """
            <script>
            WITH events AS (
                SELECT r.tea_id, r.user_id, r.tea_name_snapshot, r.category_snapshot,
                       r.first_recommended_at AS snapshot_at, r.id AS event_id, 0 AS is_favorite
                FROM tea_recommend_log r
                WHERE 1 = 1 """ + R_FILTER + """
                UNION ALL
                SELECT f.tea_id, f.user_id, f.tea_name_snapshot, f.category_snapshot,
                       f.created_at AS snapshot_at, f.id AS event_id, 1 AS is_favorite
                FROM tea_favorite_log f
                WHERE 1 = 1 AND f.action = 'ADD' """ + F_FILTER + """
            ),
            ranked AS (
                SELECT events.*, ROW_NUMBER() OVER (
                    PARTITION BY tea_id ORDER BY snapshot_at DESC, is_favorite DESC, event_id DESC
                ) AS snapshot_rank FROM events
            )
            SELECT tea_id AS teaId,
                   MAX(CASE WHEN snapshot_rank = 1 THEN tea_name_snapshot END) AS teaName,
                   MAX(CASE WHEN snapshot_rank = 1 THEN category_snapshot END) AS category,
                   COUNT(DISTINCT CASE WHEN is_favorite = 0 THEN user_id END) AS recommendUsers,
                   COUNT(CASE WHEN is_favorite = 0 THEN 1 END) AS recommendCount,
                   COUNT(DISTINCT CASE WHEN is_favorite = 1 THEN user_id END) AS favoriteUsers,
                   COUNT(CASE WHEN is_favorite = 1 THEN 1 END) AS validFavoriteCount
            FROM ranked GROUP BY tea_id
            </script>
            """;

    @Select(TEA_RANKING)
    List<TeaRow> selectTeaRows(@Param("filter") Filter filter);

    String CATEGORY_RANKING = """
            <script>
            WITH rec AS (
                SELECT r.category_snapshot AS category,
                       COUNT(DISTINCT r.user_id) AS recommend_users,
                       COUNT(*) AS recommend_count
                FROM tea_recommend_log r
                WHERE 1 = 1 """ + R_FILTER + """
                GROUP BY r.category_snapshot
            ),
            fav AS (
                SELECT f.category_snapshot AS category,
                       COUNT(DISTINCT f.user_id) AS favorite_users,
                       COUNT(*) AS valid_favorite_count
                FROM tea_favorite_log f
                WHERE 1 = 1 AND f.action = 'ADD' """ + F_FILTER + """
                GROUP BY f.category_snapshot
            ),
            category_keys AS (
                SELECT category FROM rec
                UNION
                SELECT category FROM fav
            )
            SELECT k.category AS category,
                   COALESCE(r.recommend_users, 0) AS recommendUsers,
                   COALESCE(r.recommend_count, 0) AS recommendCount,
                   COALESCE(f.favorite_users, 0) AS favoriteUsers,
                   COALESCE(f.valid_favorite_count, 0) AS validFavoriteCount
            FROM category_keys k
            LEFT JOIN rec r ON r.category = k.category
            LEFT JOIN fav f ON f.category = k.category
            </script>
            """;

    @Select(CATEGORY_RANKING)
    List<CategoryRow> selectCategoryRows(@Param("filter") Filter filter);

    String CONVERSION = """
            <script>
            WITH ranked AS (
                SELECT r.id, r.user_id, r.tea_id, r.province_code, r.city_code,
                       r.tea_name_snapshot, r.category_snapshot, ROW_NUMBER() OVER (
                    PARTITION BY r.tea_id ORDER BY r.first_recommended_at DESC, r.id DESC
                ) AS snapshot_rank
                FROM tea_recommend_log r
                WHERE 1 = 1 """ + R_FILTER + """
            )
            SELECT r.tea_id AS teaId,
                   MAX(CASE WHEN r.snapshot_rank = 1 THEN r.tea_name_snapshot END) AS teaName,
                   MAX(CASE WHEN r.snapshot_rank = 1 THEN r.category_snapshot END) AS category,
                   COUNT(DISTINCT r.user_id) AS recommendUsers,
                   COUNT(DISTINCT CASE WHEN f.id IS NOT NULL THEN r.user_id END) AS convertedUsers
            FROM ranked r
            """ + ATTRIBUTION_JOIN + """
            GROUP BY r.tea_id
            </script>
            """;

    @Select(CONVERSION)
    List<ConversionRow> selectConversionRows(@Param("filter") Filter filter);
}
