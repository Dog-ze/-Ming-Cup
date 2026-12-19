package com.example.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 只记录分类和处理指标，不保存问题、对话、回答或异常正文。 */
@Data
@TableName("ai_question_log")
public class AiQuestionLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String requestId;
    private String scope;
    private String intent;
    private String teaName;
    private String status;
    private Integer retryCount;
    private Long durationMs;
    private String errorStage;
    private String errorCode;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
