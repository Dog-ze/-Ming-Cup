package com.example.backend.entity;

import lombok.Data;
import java.time.LocalDateTime;

@Data
public class TeaFavoriteLog {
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
    private String action;
    private String operationSource;
    private Long recommendLogId;
    private LocalDateTime attributedAt;
    private LocalDateTime createdAt;
}
