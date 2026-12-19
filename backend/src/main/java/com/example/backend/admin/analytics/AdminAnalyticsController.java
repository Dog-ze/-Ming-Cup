package com.example.backend.admin.analytics;

import com.example.backend.admin.analytics.dto.AnalyticsQuery;
import com.example.backend.admin.analytics.vo.AdminAnalyticsVO;
import com.example.backend.admin.user.vo.AdminPageVO;
import com.example.backend.common.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api/admin/analytics")
@RequiredArgsConstructor
public class AdminAnalyticsController {
    private final AdminAnalyticsService service;

    @GetMapping("/overview")
    public Result<AdminAnalyticsVO.Overview> overview(@ModelAttribute AnalyticsQuery query) {
        return Result.ok(service.overview(query));
    }

    @GetMapping("/regions")
    public Result<AdminPageVO<AdminAnalyticsVO.RegionRow>> regions(@ModelAttribute AnalyticsQuery query) {
        return Result.ok(service.regions(query));
    }

    @GetMapping("/tea-ranking")
    public Result<AdminPageVO<AdminAnalyticsVO.TeaRow>> teaRanking(@ModelAttribute AnalyticsQuery query) {
        return Result.ok(service.teaRanking(query));
    }

    @GetMapping("/category-ranking")
    public Result<AdminPageVO<AdminAnalyticsVO.CategoryRow>> categoryRanking(@ModelAttribute AnalyticsQuery query) {
        return Result.ok(service.categoryRanking(query));
    }

    @GetMapping("/conversion")
    public Result<AdminPageVO<AdminAnalyticsVO.ConversionRow>> conversion(@ModelAttribute AnalyticsQuery query) {
        return Result.ok(service.conversion(query));
    }

    @GetMapping("/trend")
    public Result<AdminAnalyticsVO.Trend> trend(@ModelAttribute AnalyticsQuery query) {
        return Result.ok(service.trend(query));
    }

    @ExceptionHandler({BindException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class})
    public Result<Void> invalidQuery() {
        return Result.fail(400, "查询参数格式不正确");
    }
}
