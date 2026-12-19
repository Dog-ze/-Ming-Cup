package com.example.backend.admin.ai.settlement.mapper;

import com.example.backend.admin.ai.settlement.vo.AdminAiSettlementPointVO;
import com.example.backend.admin.ai.settlement.vo.AdminAiSettlementRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 异常积分核对只读查询，不提供任何人工改状态或补发积分的 SQL。 */
@Mapper
public interface AdminAiSettlementMapper {
    record Filter(Long userId, String requestId, String status, boolean onlyAbnormal) {
    }

    String COLUMNS = """
            id, user_id AS userId, request_id AS requestId, charged_points AS chargedPoints,
            status, retry_count AS retryCount, error_reason AS errorReason,
            refund_error_reason AS refundErrorReason, delivery_started_at AS deliveryStartedAt,
            refund_next_retry_at AS refundNextRetryAt, finished_at AS finishedAt,
            created_at AS createdAt, updated_at AS updatedAt
            """;

    String FILTERS = """
            <where>
              <if test="filter.userId != null">AND user_id = #{filter.userId}</if>
              <if test="filter.requestId != null">
                AND request_id = #{filter.requestId}
                AND CAST(request_id AS BINARY) = CAST(#{filter.requestId} AS BINARY)
              </if>
              <if test="filter.status != null">AND status = #{filter.status}</if>
              <if test="filter.onlyAbnormal">
                AND status IN ('REFUND_PENDING','REFUNDING','REVIEW_REQUIRED')
              </if>
            </where>
            """;

    @Select("<script>SELECT " + COLUMNS + " FROM ai_chat_request " + FILTERS
            + " ORDER BY created_at DESC, id DESC LIMIT #{pageSize} OFFSET #{offset}</script>")
    List<AdminAiSettlementRow> selectPage(@Param("filter") Filter filter, @Param("offset") long offset,
                                          @Param("pageSize") long pageSize);

    @Select("<script>SELECT COUNT(*) FROM ai_chat_request " + FILTERS + "</script>")
    long count(@Param("filter") Filter filter);

    @Select("SELECT " + COLUMNS + " FROM ai_chat_request WHERE id = #{id}")
    AdminAiSettlementRow selectDetail(@Param("id") Long id);

    @Select("""
            SELECT id, type, change_amount AS changeAmount, balance_after AS balanceAfter,
                   business_key AS businessKey, status, description, created_at AS createdAt
            FROM user_point_transaction
            WHERE user_id = #{userId}
              AND (related_record_id = #{settlementId}
                   OR business_key IN (#{debitKey}, #{refundKey}))
            ORDER BY created_at ASC, id ASC
            """)
    List<AdminAiSettlementPointVO> selectPointRecords(@Param("userId") Long userId,
                                                       @Param("settlementId") Long settlementId,
                                                       @Param("debitKey") String debitKey,
                                                       @Param("refundKey") String refundKey);
}
