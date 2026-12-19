package com.example.backend.entity;

import lombok.Data;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 茶叶推荐记录。 */
@Data
public class TeaRecommendLog {
    private Long id;
    private Long userId;
    private Long teaId;
    private String teaNameSnapshot;
    private String categorySnapshot;
    private String provinceCode;
    private String provinceName;
    private String cityCode;
    private String cityName;
    private String locationSource;
    private LocalDate recommendDate;
    private Integer personalized;
    private String climateTag;
    private String algorithmVersion;
    private LocalDateTime firstRecommendedAt;
    private LocalDateTime lastRecommendedAt;
}
