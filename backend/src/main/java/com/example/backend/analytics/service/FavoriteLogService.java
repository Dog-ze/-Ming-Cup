package com.example.backend.analytics.service;

import com.example.backend.analytics.model.FavoriteAction;
import com.example.backend.analytics.model.OperationSource;
import com.example.backend.analytics.region.RecommendRegionService;
import com.example.backend.analytics.region.RegionSnapshot;
import com.example.backend.entity.TeaFavoriteLog;
import com.example.backend.favorite.dto.FavoriteOperationRequest;
import com.example.backend.mapper.AnalyticsPreferenceMapper;
import com.example.backend.mapper.TeaFavoriteLogMapper;
import com.example.backend.mapper.TeaFavoriteMapper.TeaSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

@Service
@RequiredArgsConstructor
public class FavoriteLogService {
    private final TeaFavoriteLogMapper logMapper;
    private final AnalyticsPreferenceMapper preferenceMapper;
    private final RecommendRegionService regionService;

    public record Context(RegionSnapshot region, OperationSource operationSource, Long recommendLogId) {
        public static Context unknown() {
            return new Context(RegionSnapshot.unknown(), OperationSource.UNKNOWN, null);
        }
    }

    // 避免在持有数据库行锁时执行网络定位。
    public Context prepare(Long userId, FavoriteOperationRequest request) {
        if (request == null) return Context.unknown();
        OperationSource source;
        try { source = OperationSource.valueOf(request.operationSource()); }
        catch (IllegalArgumentException | NullPointerException e) { source = OperationSource.UNKNOWN; }
        if (!preferenceMapper.isEnabled(userId)) {
            return new Context(RegionSnapshot.unknown(), source, null);
        }
        RegionSnapshot region = regionService.resolve(request.province(), request.city(), request.locationSource(),
                request.longitude(), request.latitude(), request.coordinateSystem());
        Long id = null;
        if (source == OperationSource.HOME && request.recommendLogId() != null) {
            try {
                long parsed = Long.parseLong(request.recommendLogId());
                if (parsed > 0) id = parsed;
            } catch (NumberFormatException ignored) { /* 普通收藏，不归因 */ }
        }
        return new Context(region, source, id);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(Long userId, Long teaId, FavoriteAction action, TeaSnapshot tea, Context context) {
        if (context == null) context = Context.unknown();
        var region = context.region();
        var now = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).truncatedTo(ChronoUnit.MILLIS);
        var log = new TeaFavoriteLog();
        log.setUserId(userId);
        log.setTeaId(teaId);
        if (tea != null) {
            log.setTeaNameSnapshot(tea.getName());
            log.setCategorySnapshot(tea.getCategory());
        } else {
            var previous = logMapper.findLastTeaSnapshot(userId, teaId);
            log.setTeaNameSnapshot(previous == null ? "已删除茶叶 #" + teaId : previous.getTeaNameSnapshot());
            log.setCategorySnapshot(previous == null ? "未知" : previous.getCategorySnapshot());
        }
        log.setProvinceCode(region.provinceCode());
        log.setProvinceName(region.provinceName());
        log.setCityCode(region.cityCode());
        log.setCityName(region.cityName());
        log.setLocationSource(region.locationSource().name());
        log.setAction(action.name());
        log.setOperationSource(context.operationSource().name());
        log.setCreatedAt(now);
        if (action == FavoriteAction.ADD && context.operationSource() == OperationSource.HOME
                && region.isKnown() && context.recommendLogId() != null) {
            var attributed = logMapper.findValidRecommendation(context.recommendLogId(), userId, teaId,
                    region.provinceCode(), region.cityCode(), now);
            if (attributed != null) {
                log.setRecommendLogId(context.recommendLogId());
                log.setAttributedAt(attributed);
            }
        }
        if (logMapper.insert(log) != 1) throw new IllegalStateException("收藏历史写入失败");
    }
}
