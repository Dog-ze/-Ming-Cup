package com.example.backend.favorite.vo;

import java.time.LocalDateTime;
import java.util.List;

public record TeaFavoriteVO(Long teaId, String name, String category, String imageUrl,
                            List<String> flavors, String caffeine, Integer brewTemp, Integer brewTime,
                            LocalDateTime favoritedAt) {}
