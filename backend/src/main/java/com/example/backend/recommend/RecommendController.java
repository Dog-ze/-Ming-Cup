package com.example.backend.recommend;

import com.example.backend.analytics.service.RecommendAnalyticsService;
import com.example.backend.common.Result;
import com.example.backend.recommend.vo.RecommendResponseVO;
import lombok.AllArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.example.backend.common.BizException;
import org.springframework.util.MultiValueMap;
import java.util.ArrayList;
import java.util.List;
import java.math.BigDecimal;

@RestController
@RequestMapping("/api/recommend")
@AllArgsConstructor
public class RecommendController {
    private final RecommendService recommendService;
    private final RecommendAnalyticsService analyticsService;

    @GetMapping
    public ResponseEntity<Result<RecommendResponseVO>> getRecommend(
            @RequestParam(required = false) String city,
            @RequestParam(required = false) BigDecimal longitude,
            @RequestParam(required = false) BigDecimal latitude,
            @RequestParam(required = false) String province,
            @RequestParam(required = false, defaultValue = "UNKNOWN") String locationSource,
            @RequestParam(required = false) String coordinateSystem,
            @RequestParam MultiValueMap<String, String> params) {
        RecommendResponseVO response = recommendService.recommend(city, longitude, latitude,
                parseExclusions(params.get("excludeTeaIds")));
        RecommendResponseVO result = analyticsService.record(response, province, city,
                locationSource, longitude, latitude, coordinateSystem);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.ok(result));
    }

    // 同时支持逗号分隔和重复查询参数，身份只从服务端登录上下文读取。
    static List<Long> parseExclusions(List<String> values) {
        if (values == null) return List.of();
        List<Long> ids = new ArrayList<>();
        for (String value : values) {
            if (value.isBlank()) continue;
            for (String part : value.split(",", -1)) {
                try {
                    if (!part.matches("[0-9]+")) throw new NumberFormatException();
                    ids.add(Long.parseLong(part));
                } catch (NumberFormatException invalid) {
                    throw new BizException(400, "排除的茶叶 ID 必须为正整数");
                }
            }
        }
        return ids;
    }
}
