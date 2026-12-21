package com.example.backend.admin.ai.mapper;

import com.example.backend.admin.ai.vo.AdminAiLogVO;
import com.example.backend.admin.ai.vo.AdminAiIntentVO;
import com.example.backend.admin.ai.vo.AdminAiTeaRankVO;
import com.example.backend.admin.ai.vo.AdminAiTrendVO;
import com.example.backend.admin.ai.vo.AdminAiErrorVO;
import com.example.backend.admin.ai.vo.AdminAiErrorSummaryVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface AdminAiQueryMapper {
    record Filter(Long userId, String requestId, String teaName, String scope, String intent, String status,
                  LocalDateTime startAt, LocalDateTime endExclusiveAt, String statusGroup,
                  boolean exactTeaName, boolean hasDuration) {
        public Filter(Long userId, String requestId, String teaName, String scope, String intent, String status,
                      LocalDateTime startAt, LocalDateTime endExclusiveAt) {
            this(userId, requestId, teaName, scope, intent, status, startAt, endExclusiveAt, null, false, false);
        }
    }

    String BASE_COLUMNS = """
            id, user_id AS userId, request_id AS requestId, scope, intent, tea_name AS teaName,
            status, retry_count AS retryCount, duration_ms AS durationMs, error_stage AS errorStage,
            error_code AS errorCode, created_at AS createdAt, updated_at AS updatedAt
            """;
    String COLUMNS = BASE_COLUMNS + """
            , retry_stage AS retryStage, retry_reason AS retryReason,
            retry_elapsed_ms AS retryElapsedMs, retry_delay_ms AS retryDelayMs
            """;

    // 两个列表及统计共用用户、请求号和日期条件。请求 ID 区分大小写。
    String COMMON = """
              <if test="filter.userId != null">AND user_id = #{filter.userId}</if>
              <if test="filter.requestId != null">
                AND request_id = #{filter.requestId}
                AND CAST(request_id AS BINARY) = CAST(#{filter.requestId} AS BINARY)
              </if>
              <if test="filter.startAt != null">AND created_at &gt;= #{filter.startAt}</if>
              <if test="filter.endExclusiveAt != null">AND created_at &lt; #{filter.endExclusiveAt}</if>
            """;

    String FILTERS = "<where>" + COMMON + """
              <if test="filter.teaName != null">
                <choose>
                  <when test="filter.exactTeaName">AND TRIM(tea_name) = #{filter.teaName}</when>
                  <otherwise>AND LOCATE(#{filter.teaName}, tea_name) &gt; 0</otherwise>
                </choose>
              </if>
              <if test="filter.scope != null">AND scope = #{filter.scope}</if>
              <if test="filter.intent != null">AND intent = #{filter.intent}</if>
              <if test="filter.status != null">AND status = #{filter.status}</if>
              <if test="filter.statusGroup != null">
                <choose>
                  <when test="filter.statusGroup == 'NORMAL'">
                    AND status IN ('SUCCESS','OUT_OF_SCOPE','CLARIFICATION','TEA_NOT_FOUND')
                  </when>
                  <when test="filter.statusGroup == 'FAILED_ONLY'">AND status IN ('FAILED','REFUND_FAILED')</when>
                  <when test="filter.statusGroup == 'FINISHED'">AND status != 'PROCESSING'</when>
                  <otherwise>AND 1 = 0</otherwise>
                </choose>
              </if>
              <if test="filter.hasDuration">AND duration_ms IS NOT NULL</if>
            </where>
            """;

    @Select("<script>SELECT " + COLUMNS + " FROM ai_question_log " + FILTERS
            + " ORDER BY created_at DESC, id DESC LIMIT #{pageSize} OFFSET #{offset}</script>")
    List<AdminAiLogVO> selectPage(@Param("filter") Filter filter, @Param("offset") long offset,
                                 @Param("pageSize") long pageSize);

    @Select("<script>SELECT COUNT(*) FROM ai_question_log " + FILTERS + "</script>")
    long count(@Param("filter") Filter filter);

    @Select("SELECT " + COLUMNS + " FROM ai_question_log WHERE id = #{id}")
    AdminAiLogVO selectDetail(@Param("id") Long id);

    record ErrorFilter(Long userId, String requestId, String errorType, String errorStage, String errorCode,
                       LocalDateTime startAt, LocalDateTime endExclusiveAt, LocalDateTime timeoutBefore,
                       boolean failedOnly) {
        public ErrorFilter(Long userId, String requestId, String errorType, String errorStage, String errorCode,
                           LocalDateTime startAt, LocalDateTime endExclusiveAt, LocalDateTime timeoutBefore) {
            this(userId, requestId, errorType, errorStage, errorCode, startAt, endExclusiveAt, timeoutBefore, false);
        }
    }

    // 待核对仅为查询时的分类，不改写 PROCESSING。括号确保所有异常都受公共筛选条件限制。
    String ERROR_BASE = """
            FROM ai_question_log
            WHERE (status IN ('FAILED', 'REFUND_FAILED')
                   <if test="!filter.failedOnly">
                     OR (status = 'PROCESSING' AND created_at &lt; #{filter.timeoutBefore})
                   </if>
                  )
            """ + COMMON + """
            <if test="filter.errorStage != null">AND error_stage = #{filter.errorStage}</if>
            <if test="filter.errorCode != null">AND error_code = #{filter.errorCode}</if>
            """;

    String ERROR_LIST = ERROR_BASE + """
            <if test="filter.errorType != null">
              <choose>
                <when test="filter.errorType == 'TIMEOUT_PENDING'">AND status = 'PROCESSING'</when>
                <otherwise>AND status = #{filter.errorType}</otherwise>
              </choose>
            </if>
            """;

    @Select("<script>SELECT " + BASE_COLUMNS + """
            , CASE WHEN status = 'PROCESSING' THEN 'TIMEOUT_PENDING' ELSE status END AS errorType
            """ + ERROR_LIST + """
            ORDER BY CASE status WHEN 'REFUND_FAILED' THEN 0 ELSE 1 END,
                     created_at DESC, id DESC
            LIMIT #{pageSize} OFFSET #{offset}</script>
            """)
    List<AdminAiErrorVO> selectErrorPage(@Param("filter") ErrorFilter filter,
                                        @Param("offset") long offset, @Param("pageSize") long pageSize);

    @Select("<script>SELECT COUNT(*) " + ERROR_LIST + "</script>")
    long countErrors(@Param("filter") ErrorFilter filter);

    // 统计卡片不按选中的类别过滤，空集也返回四个 0。
    @Select("""
            <script>SELECT COUNT(*) AS totalCount,
              COUNT(CASE WHEN status = 'FAILED' THEN 1 END) AS failedCount,
              COUNT(CASE WHEN status = 'REFUND_FAILED' THEN 1 END) AS refundFailedCount,
              COUNT(CASE WHEN status = 'PROCESSING' THEN 1 END) AS timeoutPendingCount
            """ + ERROR_BASE + "</script>")
    AdminAiErrorSummaryVO selectErrorSummary(@Param("filter") ErrorFilter filter);

    record OverviewFilter(LocalDateTime startAt, LocalDateTime endExclusiveAt) {}

    // 仅在分组时提取日期，时间筛选直接比较 created_at。
    String OVERVIEW_RANGE = """
            FROM ai_question_log
            WHERE created_at &gt;= #{filter.startAt}
            <if test="filter.endExclusiveAt != null">
              AND created_at &lt; #{filter.endExclusiveAt}
            </if>
            """;

    // 超时待核对仍属处理中，不能计入概览失败数。
    String FAILURE_COUNT = "COUNT(CASE WHEN status IN ('FAILED','REFUND_FAILED') THEN 1 END) AS failureCount";

    @Select("""
            <script>SELECT COUNT(*) AS totalCount,
              COUNT(CASE WHEN status IN ('SUCCESS','OUT_OF_SCOPE','CLARIFICATION','TEA_NOT_FOUND')
                         THEN 1 END) AS normalCount,
            """ + FAILURE_COUNT + """
              , COUNT(CASE WHEN status = 'PROCESSING' THEN 1 END) AS processingCount,
              AVG(CASE WHEN status != 'PROCESSING' THEN duration_ms END) AS averageDurationMs,
              COALESCE(SUM(retry_count), 0) AS retryTotal
            """ + OVERVIEW_RANGE + "</script>")
    AdminAiStatisticsRow selectOverviewStatistics(@Param("filter") OverviewFilter filter);

    @Select("<script>SELECT DATE(created_at) AS `date`, COUNT(*) AS totalCount, "
            + FAILURE_COUNT + " " + OVERVIEW_RANGE
            + " GROUP BY DATE(created_at) ORDER BY DATE(created_at)</script>")
    List<AdminAiTrendVO> selectOverviewTrend(@Param("filter") OverviewFilter filter);

    @Select("<script>SELECT intent, COUNT(*) AS `count` " + OVERVIEW_RANGE + """
            AND scope = 'IN_SCOPE' AND TRIM(intent) != ''
            GROUP BY intent ORDER BY COUNT(*) DESC, intent ASC</script>
            """)
    List<AdminAiIntentVO> selectIntentDistribution(@Param("filter") OverviewFilter filter);

    String TEA_RANK_SELECT = "<script>SELECT TRIM(tea_name) AS teaName, COUNT(*) AS `count` " + OVERVIEW_RANGE;
    String TEA_RANK_ORDER = """
            AND TRIM(tea_name) != ''
            GROUP BY TRIM(tea_name)
            ORDER BY COUNT(*) DESC, TRIM(tea_name) ASC LIMIT 10</script>
            """;

    @Select(TEA_RANK_SELECT + " AND scope = 'IN_SCOPE' " + TEA_RANK_ORDER)
    List<AdminAiTeaRankVO> selectTeaRanking(@Param("filter") OverviewFilter filter);

    @Select(TEA_RANK_SELECT + " AND status = 'TEA_NOT_FOUND' " + TEA_RANK_ORDER)
    List<AdminAiTeaRankVO> selectMissingTeaRanking(@Param("filter") OverviewFilter filter);
}
