package com.example.backend.favorite.vo;

import java.util.List;

public record TeaFavoritePageVO(List<TeaFavoriteVO> records, long total, int page, int pageSize, boolean hasMore) {}
