package com.example.backend.ai.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;
import com.example.backend.ai.TeaQuestionClassifier.Turn;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** 用户提交给流式问茶接口的问题与当前位置。 */
public record AiChatRequest(
        @NotBlank(message = "问题不能为空") @Size(max = 1000, message = "问题不能超过 1000 个字符") String message,
        @Size(max = 32, message = "城市名称不能超过 32 个字符")
        @Pattern(regexp = "^[\\p{IsHan}A-Za-z]*$", message = "城市名称格式不正确") String city,
        @DecimalMin(value = "-180.0", message = "经度不正确")
        @DecimalMax(value = "180.0", message = "经度不正确") BigDecimal longitude,
        @DecimalMin(value = "-90.0", message = "纬度不正确")
        @DecimalMax(value = "90.0", message = "纬度不正确") BigDecimal latitude,
        @NotBlank(message = "请求标识不能为空")
        @Size(max = 64, message = "请求标识不能超过 64 个字符")
        @Pattern(regexp = "^[A-Za-z0-9_-]+$", message = "请求标识格式不正确") String requestId,
        @Size(max = 8) List<@NotNull @Valid Turn> history,
        Boolean supportsBrewCard,
        Boolean supportsRecommendCards,
        Boolean supportsFollowUps,
        Boolean supportsSources,
        Boolean locationConfirmed,
        @Size(max = 24) List<@NotNull @Positive Long> previousRecommendedTeaIds,
        Boolean supportsRecommendationState,
        String recommendationState,
        Boolean adjacentRecommendation
) {
    public AiChatRequest(String message,String city,BigDecimal longitude,BigDecimal latitude,String requestId,
                         List<Turn> history,Boolean supportsBrewCard,Boolean supportsRecommendCards,
                         Boolean supportsFollowUps,Boolean supportsSources,Boolean locationConfirmed,
                         List<Long> previousRecommendedTeaIds,Boolean supportsRecommendationState,String recommendationState) {
        this(message,city,longitude,latitude,requestId,history,supportsBrewCard,supportsRecommendCards,
                supportsFollowUps,supportsSources,locationConfirmed,previousRecommendedTeaIds,
                supportsRecommendationState,recommendationState,true);
    }
    public AiChatRequest(String message, String city, BigDecimal longitude, BigDecimal latitude,
                         String requestId, List<Turn> history, Boolean supportsBrewCard, Boolean supportsRecommendCards,
                         Boolean supportsFollowUps, Boolean supportsSources, Boolean locationConfirmed,
                         List<Long> previousRecommendedTeaIds) {
        this(message, city, longitude, latitude, requestId, history, supportsBrewCard, supportsRecommendCards,
                supportsFollowUps, supportsSources, locationConfirmed, previousRecommendedTeaIds, false, null);
    }
    public AiChatRequest(String message, String city, BigDecimal longitude, BigDecimal latitude,
                         String requestId, List<Turn> history, Boolean supportsBrewCard, Boolean supportsRecommendCards,
                         Boolean supportsFollowUps, Boolean supportsSources, Boolean locationConfirmed) {
        this(message, city, longitude, latitude, requestId, history, supportsBrewCard, supportsRecommendCards,
                supportsFollowUps, supportsSources, locationConfirmed, List.of());
    }
    public AiChatRequest(String message, String city, BigDecimal longitude, BigDecimal latitude,
                         String requestId, List<Turn> history, Boolean supportsBrewCard, Boolean supportsRecommendCards,
                         Boolean supportsFollowUps) {
        this(message, city, longitude, latitude, requestId, history, supportsBrewCard, supportsRecommendCards,
                supportsFollowUps, false, false);
    }

    public AiChatRequest(String message, String city, BigDecimal longitude, BigDecimal latitude,
                         String requestId, List<Turn> history, Boolean supportsBrewCard, Boolean supportsRecommendCards) {
        this(message, city, longitude, latitude, requestId, history, supportsBrewCard, supportsRecommendCards, false);
    }

    public AiChatRequest {
        if (history == null) history = List.of();
        if (previousRecommendedTeaIds == null) previousRecommendedTeaIds = List.of();
    }

    public AiChatRequest(String message, String city, BigDecimal longitude, BigDecimal latitude,
                         String requestId, List<Turn> history) {
        this(message, city, longitude, latitude, requestId, history, false, false);
    }

    public AiChatRequest(String message, String city, BigDecimal longitude, BigDecimal latitude,
                         String requestId, List<Turn> history, Boolean supportsBrewCard) {
        this(message, city, longitude, latitude, requestId, history, supportsBrewCard, false);
    }

    public AiChatRequest(String message, String city, BigDecimal longitude, BigDecimal latitude, String requestId) {
        this(message, city, longitude, latitude, requestId, List.of());
    }
    /** 仅用于保留既有单元测试的构造方式；HTTP 请求仍必须提供 requestId。 */
    public AiChatRequest(String message, String city, BigDecimal longitude, BigDecimal latitude) {
        this(message, city, longitude, latitude, "test-request");
    }
}

