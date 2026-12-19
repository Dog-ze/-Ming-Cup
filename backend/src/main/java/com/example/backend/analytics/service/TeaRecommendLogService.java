package com.example.backend.analytics.service;

import com.example.backend.analytics.region.RegionSnapshot;
import com.example.backend.entity.TeaRecommendLog;
import com.example.backend.mapper.AnalyticsPreferenceMapper;
import com.example.backend.mapper.TeaRecommendLogMapper;
import com.example.backend.recommend.vo.RecommendationVO;
import com.example.backend.recommend.vo.RecommendResponseVO;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

@Service
@AllArgsConstructor
public class TeaRecommendLogService {
    private static final ZoneId STATISTICS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String ALGORITHM_VERSION = "weather-questionnaire-v1";
    private final TeaRecommendLogMapper logMapper;
    private final AnalyticsPreferenceMapper preferenceMapper;

    @Transactional
    public RecommendResponseVO saveRecommendations(Long userId, RegionSnapshot region,
                                                    RecommendResponseVO response) {
        if (userId == null || response == null || response.recommendations() == null
                || response.recommendations().isEmpty()) return response;
        if (!Integer.valueOf(1).equals(preferenceMapper.lockEnabled(userId))) return response;
        LocalDateTime now = LocalDateTime.now(STATISTICS_ZONE).truncatedTo(ChronoUnit.MILLIS);
        List<RecommendationVO> result = new ArrayList<>();
        for (RecommendationVO recommendation : response.recommendations()) {
            TeaRecommendLog log = buildLog(userId, region, response, recommendation, now);
            logMapper.upsert(log);
            Long id = logMapper.findLogId(log);
            if (id == null) throw new IllegalStateException("推荐记录保存后未找到对应ID");
            result.add(recommendation.withRecommendLogId(id));
        }
        return new RecommendResponseVO(
                response.weather(), response.personalized(), List.copyOf(result), response.weatherReliable());
    }

    private TeaRecommendLog buildLog(Long userId, RegionSnapshot region, RecommendResponseVO response,
                                     RecommendationVO recommendation, LocalDateTime now) {
        TeaRecommendLog log = new TeaRecommendLog();
        log.setUserId(userId);
        log.setTeaId(recommendation.teaId());
        log.setTeaNameSnapshot(recommendation.name());
        log.setCategorySnapshot(recommendation.category());
        log.setProvinceCode(region.provinceCode());
        log.setProvinceName(region.provinceName());
        log.setCityCode(region.cityCode());
        log.setCityName(region.cityName());
        log.setLocationSource(region.locationSource().name());
        log.setRecommendDate(now.toLocalDate());
        log.setPersonalized(response.personalized() ? 1 : 0);
        log.setClimateTag(response.weather() == null ? null : response.weather().climateTag());
        log.setAlgorithmVersion(ALGORITHM_VERSION);
        log.setFirstRecommendedAt(now);
        log.setLastRecommendedAt(now);
        return log;
    }
}
