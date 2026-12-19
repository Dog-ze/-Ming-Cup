package com.example.backend.favorite.dto;

import java.math.BigDecimal;

public record FavoriteOperationRequest(String recommendLogId, String operationSource,
                                       String province, String city, String locationSource,
                                       BigDecimal longitude, BigDecimal latitude, String coordinateSystem) {}
