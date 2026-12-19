package com.example.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.backend.entity.AiChatSettlement;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface AiChatSettlementMapper extends BaseMapper<AiChatSettlement> {
    @Select("select * from ai_chat_request where user_id = #{userId} and request_id = #{requestId}")
    AiChatSettlement findByUserAndRequest(@Param("userId") Long userId, @Param("requestId") String requestId);

    @Select("select * from ai_chat_request where id = #{id} for update")
    AiChatSettlement selectByIdForUpdate(@Param("id") long id);

    @Update("update ai_chat_request set delivery_started_at = #{now}, updated_at = #{now} " +
            "where id = #{id} and attempt_token = #{token} and status = 'PROCESSING' " +
            "and delivery_started_at is null")
    int markDeliveryStarted(@Param("id") long id, @Param("token") String token,
                            @Param("now") LocalDateTime now);

    /** done 帧已交给响应通道只代表服务端写出完成，必须等客户端回执后才可确认交付。 */
    @Update("update ai_chat_request set delivery_done_at = #{now}, updated_at = #{now} " +
            "where id = #{id} and attempt_token = #{token} and delivery_started_at is not null " +
            "and delivery_done_at is null and status in ('PROCESSING', 'REVIEW_REQUIRED')")
    int markDeliveryDone(@Param("id") long id, @Param("token") String token,
                         @Param("now") LocalDateTime now);

    /** 仅接受本人请求的回执；没有服务端 done 记录、已进入退款流程或已退款的记录不能确认成功。 */
    @Update("update ai_chat_request set status = 'SUCCESS', error_reason = null, refund_error_reason = null, " +
            "refund_next_retry_at = null, finished_at = #{now}, updated_at = #{now} " +
            "where user_id = #{userId} and request_id = #{requestId} and delivery_done_at is not null " +
            "and status in ('PROCESSING', 'REVIEW_REQUIRED')")
    int markSuccessAcknowledged(@Param("userId") Long userId, @Param("requestId") String requestId,
                                @Param("now") LocalDateTime now);

    /** 成功只认可这一次执行令牌，且必须已经真正开始向客户端发送。 */
    @Update("update ai_chat_request set status = 'SUCCESS', error_reason = null, refund_error_reason = null, " +
            "refund_next_retry_at = null, finished_at = #{now}, updated_at = #{now} " +
            "where id = #{id} and attempt_token = #{token} and delivery_started_at is not null " +
            "and status in ('PROCESSING', 'REVIEW_REQUIRED')")
    int markSuccess(@Param("id") long id, @Param("token") String token, @Param("now") LocalDateTime now);

    /** 明确失败且没有任何正文发送，才允许从 PROCESSING 或超时核对态进入待退款。 */
    @Update("update ai_chat_request set status = 'REFUND_PENDING', error_reason = #{reason}, " +
            "refund_error_reason = null, refund_next_retry_at = #{now}, finished_at = null, updated_at = #{now} " +
            "where id = #{id} and attempt_token = #{token} and delivery_started_at is null " +
            "and status in ('PROCESSING', 'REVIEW_REQUIRED')")
    int failBeforeDelivery(@Param("id") long id, @Param("token") String token,
                           @Param("reason") String reason, @Param("now") LocalDateTime now);

    /** 已输出正文后的失败只能转人工核对，不能凭异常类型退款。 */
    @Update("update ai_chat_request set status = 'REVIEW_REQUIRED', error_reason = #{reason}, " +
            "refund_next_retry_at = null, finished_at = #{now}, updated_at = #{now} " +
            "where id = #{id} and attempt_token = #{token} and delivery_started_at is not null " +
            "and status in ('PROCESSING', 'REVIEW_REQUIRED')")
    int markDeliveryUncertain(@Param("id") long id, @Param("token") String token,
                              @Param("reason") String reason, @Param("now") LocalDateTime now);

    @Select("select id from ai_chat_request where status = 'PROCESSING' and updated_at < #{cutoff} " +
            "order by id limit #{limit}")
    List<Long> selectStaleProcessingIds(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);

    @Update("update ai_chat_request set status = 'REVIEW_REQUIRED', error_reason = #{reason}, " +
            "finished_at = #{now}, updated_at = #{now} " +
            "where id = #{id} and status = 'PROCESSING' and updated_at < #{cutoff}")
    int markStaleProcessing(@Param("id") long id, @Param("cutoff") LocalDateTime cutoff,
                            @Param("reason") String reason, @Param("now") LocalDateTime now);

    @Select("select id from ai_chat_request where status = 'REFUND_PENDING' and retry_count >= #{maxRetries} " +
            "order by id limit #{limit}")
    List<Long> selectExhaustedRefundIds(@Param("maxRetries") int maxRetries, @Param("limit") int limit);

    @Update("update ai_chat_request set status = 'REVIEW_REQUIRED', " +
            "error_reason = coalesce(error_reason, #{reason}), " +
            "refund_error_reason = coalesce(refund_error_reason, #{reason}), " +
            "refund_next_retry_at = null, finished_at = coalesce(finished_at, #{now}), updated_at = #{now} " +
            "where id = #{id} and status = 'REFUND_PENDING' and retry_count >= #{maxRetries}")
    int markRefundExhausted(@Param("id") long id, @Param("maxRetries") int maxRetries,
                            @Param("reason") String reason, @Param("now") LocalDateTime now);

    @Select("select id from ai_chat_request where status = 'REFUNDING' and updated_at < #{cutoff} " +
            "order by id limit #{limit}")
    List<Long> selectExpiredRefundingIds(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);

    /** 过期租约可重新排队；已经用完次数的租约直接转人工，不增加尝试次数。 */
    @Update("update ai_chat_request set " +
            "status = case when retry_count >= #{maxRetries} then 'REVIEW_REQUIRED' else 'REFUND_PENDING' end, " +
            "refund_next_retry_at = case when retry_count >= #{maxRetries} then null else #{now} end, " +
            "error_reason = case when retry_count >= #{maxRetries} then coalesce(error_reason, #{reason}) " +
            "else error_reason end, " +
            "refund_error_reason = case when retry_count >= #{maxRetries} " +
            "then coalesce(refund_error_reason, #{reason}) else refund_error_reason end, " +
            "finished_at = case when retry_count >= #{maxRetries} then #{now} else null end, " +
            "updated_at = #{now} " +
            "where id = #{id} and status = 'REFUNDING' and updated_at < #{cutoff}")
    int recoverExpiredRefunding(@Param("id") long id, @Param("cutoff") LocalDateTime cutoff,
                                @Param("maxRetries") int maxRetries, @Param("reason") String reason,
                                @Param("now") LocalDateTime now);

    @Select("select id from ai_chat_request where status = 'REFUND_PENDING' and retry_count < #{maxRetries} " +
            "and (refund_next_retry_at is null or refund_next_retry_at <= #{now}) " +
            "order by coalesce(refund_next_retry_at, created_at), id limit #{limit}")
    List<Long> selectDueRefundIds(@Param("now") LocalDateTime now, @Param("maxRetries") int maxRetries,
                                  @Param("limit") int limit);

    /** 领取即占用一次尝试次数，用条件更新保证并发补偿只有一个执行者能成功。 */
    @Update("update ai_chat_request set status = 'REFUNDING', retry_count = retry_count + 1, " +
            "refund_error_reason = null, refund_next_retry_at = null, updated_at = #{now} " +
            "where id = #{id} and status = 'REFUND_PENDING' and retry_count < #{maxRetries} " +
            "and (refund_next_retry_at is null or refund_next_retry_at <= #{now})")
    int claimRefund(@Param("id") long id, @Param("now") LocalDateTime now,
                    @Param("maxRetries") int maxRetries);

    @Update("update ai_chat_request set status = 'REFUNDED', refund_error_reason = null, " +
            "refund_next_retry_at = null, finished_at = #{now}, updated_at = #{now} " +
            "where id = #{id} and status = 'REFUNDING' and retry_count = #{retryCount}")
    int completeRefund(@Param("id") long id, @Param("retryCount") int retryCount, @Param("now") LocalDateTime now);

    @Update("update ai_chat_request set " +
            "status = case when retry_count >= #{maxRetries} then 'REVIEW_REQUIRED' else 'REFUND_PENDING' end, " +
            "refund_error_reason = #{reason}, refund_next_retry_at = #{nextRetryAt}, " +
            "finished_at = case when retry_count >= #{maxRetries} then #{now} else null end, " +
            "updated_at = #{now} " +
            "where id = #{id} and status = 'REFUNDING' and retry_count = #{retryCount}")
    int recordRefundFailure(@Param("id") long id, @Param("retryCount") int retryCount,
                            @Param("maxRetries") int maxRetries,
                            @Param("nextRetryAt") LocalDateTime nextRetryAt,
                            @Param("reason") String reason, @Param("now") LocalDateTime now);

    /** 流水金额、状态或归属不一致时停止自动补偿，账目不变并保留原因供人工核对。 */
    @Update("update ai_chat_request set status = 'REVIEW_REQUIRED', refund_error_reason = #{reason}, " +
            "refund_next_retry_at = null, finished_at = #{now}, updated_at = #{now} " +
            "where id = #{id} and status = 'REFUNDING' and retry_count = #{retryCount}")
    int markRefundAnomaly(@Param("id") long id, @Param("retryCount") int retryCount,
                          @Param("reason") String reason, @Param("now") LocalDateTime now);
}
