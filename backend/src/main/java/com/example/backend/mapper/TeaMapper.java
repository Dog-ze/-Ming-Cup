package com.example.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.backend.entity.Tea;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface TeaMapper extends BaseMapper<Tea> {
    @Select("""
            SELECT DISTINCT t.id FROM tea_record r
            JOIN tea t ON t.name = TRIM(r.tea_name) AND t.category = r.category
            WHERE r.user_id = #{userId} AND t.enabled = 1
            """)
    List<Long> findRecordedTeaIds(@Param("userId") Long userId);

    @Select("SELECT * FROM tea WHERE enabled = 1 AND LOCATE(#{name}, name) > 0 ORDER BY id")
    List<Tea> findEnabledByNameFragment(@Param("name") String name);

    @Select("SELECT * FROM tea WHERE enabled = 1 AND LOCATE(name, #{query}) > 0 ORDER BY id")
    List<Tea> findEnabledNamesInQuestion(@Param("query") String query);

    String RANK_SCORE = """
                CASE
                    WHEN #{climateTag} = 'hot_humid' AND t.category IN ('绿茶', '白茶', '花草') THEN 20
                    WHEN #{climateTag} = 'hot' AND t.category IN ('绿茶', '白茶', '花草') THEN 15
                    WHEN #{climateTag} = 'cold' AND t.category IN ('红茶', '黑茶') THEN 20
                    WHEN #{climateTag} = 'mild' AND t.category IN ('青茶', '白茶') THEN 10
                    ELSE 0
                END
                + CASE WHEN #{purpose} IS NOT NULL
                    AND JSON_CONTAINS(t.effect_tags, JSON_QUOTE(#{purpose})) THEN 25 ELSE 0 END
                + CASE WHEN #{flavor} IS NOT NULL
                    AND JSON_CONTAINS(t.flavor_tags, JSON_QUOTE(#{flavor})) THEN 20 ELSE 0 END
                + CASE WHEN #{strength} IS NOT NULL AND t.suitable_strength = #{strength} THEN 10 ELSE 0 END
                + CASE
                    WHEN #{constitutionType} = 0 AND t.nature = '温' THEN 10
                    WHEN #{constitutionType} = 1 AND t.nature IN ('寒', '凉') THEN 10
                    ELSE 0
                END
            """;

    /** 与原有推荐使用同一排序分值。 */
    @Select("""
            SELECT t.* FROM tea t
            WHERE t.enabled = 1
              AND (#{excludeHighCaffeine} = FALSE OR t.caffeine <> '高')
            ORDER BY (""" + RANK_SCORE + """
            ) DESC, t.id ASC
            LIMIT 3
            """)
    List<Tea> selectTopRankedEnabledTea(
            @Param("climateTag") String climateTag,
            @Param("purpose") String purpose,
            @Param("flavor") String flavor,
            @Param("strength") String strength,
            @Param("constitutionType") Integer constitutionType,
            @Param("excludeHighCaffeine") boolean excludeHighCaffeine
    );

    @Select("""
            SELECT t.* FROM user_tea_favorite f JOIN tea t ON t.id=f.tea_id
            WHERE f.user_id=#{userId} AND f.status=1 AND t.enabled=1
            ORDER BY f.favorited_at DESC, f.id DESC LIMIT 21
            """)
    List<Tea> findCurrentFavoritesForAi(@Param("userId") Long userId);

    String SAME_CATEGORY = """
            EXISTS (SELECT 1 FROM user_tea_favorite f JOIN tea saved ON saved.id=f.tea_id
              WHERE f.user_id=#{userId} AND f.status=1 AND saved.enabled=1 AND saved.category=t.category)
            """;
    String SAME_FLAVOR = """
            EXISTS (SELECT 1 FROM user_tea_favorite f JOIN tea saved ON saved.id=f.tea_id
              WHERE f.user_id=#{userId} AND f.status=1 AND saved.enabled=1
                AND JSON_OVERLAPS(saved.flavor_tags,t.flavor_tags))
            """;

    // 精确茶名、茶类匹配；只对高评分茶类加一次分，低评分不惩罚整个茶类。
    String RECORD_SCORE = """
            + CASE (SELECT r.rating FROM ai_latest_ratings r
                WHERE BINARY r.tea_name=BINARY TRIM(t.name) AND BINARY r.category=BINARY t.category)
                WHEN 5 THEN 15 WHEN 4 THEN 10 WHEN 2 THEN -10 WHEN 1 THEN -20 ELSE 0 END
            + CASE WHEN EXISTS (SELECT 1 FROM ai_latest_ratings r
                WHERE BINARY r.category=BINARY t.category AND r.rating IN (4,5))
                THEN 5 ELSE 0 END
            """;

    String FEEDBACK_SCORE = """
            + CASE (SELECT f.feedback FROM user_tea_recommend_feedback f
                    WHERE f.user_id=#{userId} AND f.tea_id=t.id)
                WHEN 1 THEN 10 ELSE 0 END
            """;

    String EXCLUDE_DISLIKED = """
              AND NOT EXISTS (SELECT 1 FROM user_tea_recommend_feedback f
                WHERE f.user_id=#{userId} AND f.tea_id=t.id AND f.feedback=-1)
            """;

    /** 普通 AI 推荐：收藏匹配只加分，不限制候选必须已收藏。 */
    @Select(TeaRecordMapper.AI_RATING_CTE + """
            SELECT t.* FROM tea t
            WHERE t.enabled = 1
              AND (#{excludeHighCaffeine} = FALSE OR t.caffeine <> '高')
            """ + EXCLUDE_DISLIKED + """
            ORDER BY (""" + RANK_SCORE
            + " + CASE WHEN (" + SAME_CATEGORY + ") THEN 8 ELSE 0 END "
            + " + CASE WHEN (" + SAME_FLAVOR + ") THEN 5 ELSE 0 END "
            + RECORD_SCORE + FEEDBACK_SCORE
            + """
            ) DESC, t.id ASC LIMIT 12
            """)
    List<Tea> selectAiPersonalizedTea(
            @Param("userId") Long userId,
            @Param("climateTag") String climateTag,
            @Param("purpose") String purpose,
            @Param("flavor") String flavor,
            @Param("strength") String strength,
            @Param("constitutionType") Integer constitutionType,
            @Param("excludeHighCaffeine") boolean excludeHighCaffeine);

    /** 先按本人的收藏状态过滤，再评分和 LIMIT。未知模式默认不给候选。 */
    @Select("""
            <script>
            """ + TeaRecordMapper.AI_RATING_CTE + """
            SELECT t.* FROM tea t WHERE t.enabled=1
              AND (#{excludeHighCaffeine} = FALSE OR t.caffeine &lt;&gt; '高')
            """ + EXCLUDE_DISLIKED + """
            <choose>
                <when test="favoriteMode == 'ONLY_CURRENT'">
                    AND EXISTS (SELECT 1 FROM user_tea_favorite f
                      WHERE f.user_id=#{userId} AND f.tea_id=t.id AND f.status=1)
                </when>
                <when test="favoriteMode == 'EXCLUDE_CURRENT' or favoriteMode == 'SIMILAR_NEW'">
                    AND NOT EXISTS (SELECT 1 FROM user_tea_favorite f
                      WHERE f.user_id=#{userId} AND f.tea_id=t.id AND f.status=1)
                </when>
                <when test="favoriteMode == 'EXCLUDE_EVER'">
                    AND NOT EXISTS (SELECT 1 FROM user_tea_favorite f
                      WHERE f.user_id=#{userId} AND f.tea_id=t.id)
                </when>
                <otherwise>AND 1=0</otherwise>
            </choose>
            <if test="favoriteMode == 'SIMILAR_NEW'">
                AND (""" + SAME_CATEGORY + " OR " + SAME_FLAVOR + """
                )
            </if>
            <if test="namedIds != null and namedIds.size() > 0">
                AND t.id IN <foreach collection="namedIds" item="teaId" open="(" separator="," close=")">#{teaId}</foreach>
            </if>
            ORDER BY (""" + RANK_SCORE + RECORD_SCORE + FEEDBACK_SCORE + """
                <if test="favoriteMode == 'SIMILAR_NEW'">
                    + CASE WHEN (""" + SAME_CATEGORY + ") THEN 25 ELSE 0 END " + """
                    + CASE WHEN (""" + SAME_FLAVOR + ") THEN 20 ELSE 0 END " + """
                </if>
            ) DESC, t.id ASC LIMIT 12
            </script>
            """)
    List<Tea> selectFavoriteAwareTea(@Param("userId") Long userId,
            @Param("favoriteMode") String favoriteMode, @Param("namedIds") List<Long> namedIds,
            @Param("climateTag") String climateTag, @Param("purpose") String purpose,
            @Param("flavor") String flavor, @Param("strength") String strength,
            @Param("constitutionType") Integer constitutionType,
            @Param("excludeHighCaffeine") boolean excludeHighCaffeine);

    /** 换茶、条件调整：所有硬性条件在排序和 LIMIT 之前执行。 */
    @Select("""
            <script>
            """ + TeaRecordMapper.AI_RATING_CTE + """
            SELECT t.* FROM tea t WHERE t.enabled=1
              AND (#{excludeHighCaffeine} = FALSE OR t.caffeine &lt;&gt; '高')
            """ + EXCLUDE_DISLIKED + """
            <choose>
                <when test="favoriteMode == 'NONE' or favoriteMode == 'SIMILAR_NONE'">AND 1=1</when>
                <when test="favoriteMode == 'ONLY_CURRENT' or favoriteMode == 'SIMILAR_ONLY_CURRENT'">
                    AND EXISTS (SELECT 1 FROM user_tea_favorite f
                      WHERE f.user_id=#{userId} AND f.tea_id=t.id AND f.status=1)
                </when>
                <when test="favoriteMode == 'EXCLUDE_CURRENT' or favoriteMode == 'SIMILAR_NEW' or favoriteMode == 'SIMILAR_EXCLUDE_CURRENT'">
                    AND NOT EXISTS (SELECT 1 FROM user_tea_favorite f
                      WHERE f.user_id=#{userId} AND f.tea_id=t.id AND f.status=1)
                </when>
                <when test="favoriteMode == 'EXCLUDE_EVER' or favoriteMode == 'SIMILAR_EXCLUDE_EVER'">
                    AND NOT EXISTS (SELECT 1 FROM user_tea_favorite f
                      WHERE f.user_id=#{userId} AND f.tea_id=t.id)
                </when>
                <otherwise>AND 1=0</otherwise>
            </choose>
            <if test="favoriteMode.startsWith('SIMILAR_')">
                AND (""" + SAME_CATEGORY + " OR " + SAME_FLAVOR + """
                )
            </if>
            <if test="excludedIds != null and excludedIds.size() > 0">
                AND t.id NOT IN <foreach collection="excludedIds" item="teaId" open="(" separator="," close=")">#{teaId}</foreach>
            </if>
            <if test="namedIds != null and namedIds.size() > 0">
                AND t.id IN <foreach collection="namedIds" item="teaId" open="(" separator="," close=")">#{teaId}</foreach>
            </if>
            <if test="requiredCategory != null">AND t.category=#{requiredCategory}</if>
            <if test="requiredStrength != null">AND t.suitable_strength=#{requiredStrength}</if>
            ORDER BY (""" + RANK_SCORE + RECORD_SCORE + FEEDBACK_SCORE + """
                <if test="favoriteBoost">
                    + CASE WHEN (""" + SAME_CATEGORY + ") THEN 8 ELSE 0 END " + """
                    + CASE WHEN (""" + SAME_FLAVOR + ") THEN 5 ELSE 0 END " + """
                </if>
                <if test="favoriteMode.startsWith('SIMILAR_')">
                    + CASE WHEN (""" + SAME_CATEGORY + ") THEN 25 ELSE 0 END " + """
                    + CASE WHEN (""" + SAME_FLAVOR + ") THEN 20 ELSE 0 END " + """
                </if>
            ) DESC, t.id ASC LIMIT 12
            </script>
            """)
    List<Tea> selectAiContinuationTea(@Param("userId") Long userId,
            @Param("favoriteMode") String favoriteMode,
            @Param("excludedIds") List<Long> excludedIds,
            @Param("namedIds") List<Long> namedIds,
            @Param("requiredCategory") String requiredCategory,
            @Param("requiredStrength") String requiredStrength,
            @Param("favoriteBoost") boolean favoriteBoost,
            @Param("climateTag") String climateTag,
            @Param("purpose") String purpose,
            @Param("flavor") String flavor,
            @Param("strength") String strength,
            @Param("constitutionType") Integer constitutionType,
            @Param("excludeHighCaffeine") boolean excludeHighCaffeine);
}

