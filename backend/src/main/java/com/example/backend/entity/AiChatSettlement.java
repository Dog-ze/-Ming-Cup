package com.example.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** AI 问茶结算记录。state 由 AiChatSettlementService 以条件更新推进。 */
@Data
@TableName("ai_chat_request")
public class AiChatSettlement {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String requestId;
    private Integer chargedPoints;
    private String status;
    private Integer retryCount;
    private String attemptToken;
    private String errorReason;
    private String refundErrorReason;
    private LocalDateTime deliveryStartedAt;
    private LocalDateTime deliveryDoneAt;
    private LocalDateTime refundNextRetryAt;
    private LocalDateTime finishedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
