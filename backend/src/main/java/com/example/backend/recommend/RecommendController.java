package com.example.backend.recommend;

import com.example.backend.analytics.service.RecommendAnalyticsService;
import com.example.backend.common.Result;
import com.example.backend.recommend.vo.RecommendResponseVO;
import lombok.AllArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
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
            @RequestParam(required = false) String coordinateSystem) {
        RecommendResponseVO response = recommendService.recommend(city, longitude, latitude);
        RecommendResponseVO result = analyticsService.record(response, province, city,
                locationSource, longitude, latitude, coordinateSystem);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.ok(result));
    }
}
