package com.example.backend.analytics.service;

import com.example.backend.analytics.region.RecommendRegionService;
import com.example.backend.analytics.region.RegionSnapshot;
import com.example.backend.mapper.AnalyticsPreferenceMapper;
import com.example.backend.recommend.vo.RecommendResponseVO;
import com.example.backend.security.CurrentUser;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;

@Slf4j
@Service
@AllArgsConstructor
public class RecommendAnalyticsService {
    private final AnalyticsPreferenceMapper preferenceMapper;
    private final RecommendRegionService regionService;
    private final TeaRecommendLogService logService;
    private final AnalyticsCaptureMonitor captureMonitor;

    /** 只接收已截取的展示批次。统计失败或未授权时原样返回，保留推荐理由与翻页状态。 */
    public RecommendResponseVO record(RecommendResponseVO response, String province, String city,
                                      String locationSource, BigDecimal longitude, BigDecimal latitude,
                                      String coordinateSystem) {
        Long userId = CurrentUser.idOrNull();
        if (userId == null || response == null || response.recommendations() == null
                || response.recommendations().isEmpty()) return response;
        try {
            if (!preferenceMapper.isEnabled(userId)) return response;
            RegionSnapshot region = regionService.resolve(province, city, locationSource,
                    longitude, latitude, coordinateSystem);
            return logService.saveRecommendations(userId, region, response);
        } catch (RuntimeException e) {
            captureMonitor.recordFailure();
            log.warn("首页推荐统计保存失败，异常类型={}", e.getClass().getSimpleName());
            return response;
        }
    }
}
