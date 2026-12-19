package com.example.backend.analytics.region;

import com.example.backend.location.LocationService;
import com.example.backend.mapper.UserMapper;
import com.example.backend.security.CurrentUser;
import com.example.backend.pairing.amap.AmapCoordinateConverter;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;

@Slf4j
@Service
@AllArgsConstructor
public class RecommendRegionService {
    private final RegionResolver regionResolver;
    private final LocationService locationService;
    private final AmapCoordinateConverter coordinateConverter;
    private final UserMapper userMapper;

    public RegionSnapshot resolve(String province, String city, String locationSource,
                                  BigDecimal longitude, BigDecimal latitude, String coordinateSystem) {
        if ("MANUAL".equals(locationSource)) {
            return regionResolver.resolveManual(province, city);
        }
        if ("CONFIRMED_PROFILE".equals(locationSource)) {
            Long userId = CurrentUser.idOrNull();
            if (userId == null) return RegionSnapshot.unknown();
            var user = userMapper.selectById(userId);
            if (user == null || user.getConfirmedProvinceCode() == null || user.getConfirmedCityCode() == null
                    || !java.util.Objects.equals(user.getCity(), city)) return RegionSnapshot.unknown();
            var region = regionResolver.resolveByCode(user.getConfirmedProvinceCode(), user.getConfirmedCityCode(),
                    LocationSource.CONFIRMED_PROFILE);
            if (!matchesCity(region, city) || (province != null && !province.isBlank()
                    && !province.equals(region.provinceName()))) {
                return RegionSnapshot.unknown();
            }
            return region;
        }
        if (!"GPS".equals(locationSource) || longitude == null || latitude == null
                || longitude.abs().compareTo(BigDecimal.valueOf(180)) > 0
                || latitude.abs().compareTo(BigDecimal.valueOf(90)) > 0
                || (!"wgs84".equalsIgnoreCase(coordinateSystem)
                    && !"gcj02".equalsIgnoreCase(coordinateSystem))) {
            return RegionSnapshot.unknown();
        }
        try {
            var coordinate = coordinateConverter.toGcj02(longitude, latitude, coordinateSystem);
            String actualCity = locationService.reverseGeocode(coordinate.longitude(), coordinate.latitude());
            return regionResolver.resolveGps(null, actualCity);
        } catch (RuntimeException e) {
            log.warn("推荐统计地区解析失败，异常类型={}", e.getClass().getSimpleName());
            return RegionSnapshot.unknown();
        }
    }

    public boolean matchesCity(RegionSnapshot region, String city) {
        return region.isKnown() && region.cityCode().equals(
                regionResolver.resolveManual(region.provinceName(), city).cityCode());
    }
}
