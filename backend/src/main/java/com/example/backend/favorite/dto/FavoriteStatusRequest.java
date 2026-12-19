package com.example.backend.favorite.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

public record FavoriteStatusRequest(
        @NotEmpty(message = "茶叶编号不能为空") @Size(max = 50, message = "一次最多查询50款茶叶")
        List<@NotNull @Positive Long> teaIds) {}
