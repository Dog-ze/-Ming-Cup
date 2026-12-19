package com.example.backend.analytics.region;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.*;

/** 来源由服务端根据实际操作确定，不能把前端旧编码或默认天气城市当作已确认地区。 */
@Service
public class RegionResolver {
    record Dictionary(String version, List<RegionEntry> regions) {}
    record RegionEntry(String provinceCode, String provinceName, String cityCode,
                       String cityName, List<String> aliases) {
        RegionSnapshot snapshot(LocationSource source) {
            return new RegionSnapshot(provinceCode, provinceName, cityCode, cityName, source);
        }
    }

    private final Map<String, RegionEntry> codes = new HashMap<>();
    private final Map<String, Set<RegionEntry>> names = new HashMap<>();

    @Autowired
    public RegionResolver(ObjectMapper mapper) throws IOException {
        this(load(mapper));
    }

    private static List<RegionEntry> load(ObjectMapper mapper) throws IOException {
        try (var in = new ClassPathResource("analytics/regions.json").getInputStream()) {
            Dictionary data = mapper.readValue(in, Dictionary.class);
            if (!"ming-v1".equals(data.version())) throw new IllegalStateException("地区字典版本不匹配");
            return data.regions();
        }
    }

    RegionResolver(List<RegionEntry> entries) {
        if (entries == null || entries.isEmpty()) throw new IllegalStateException("空地区字典");
        for (RegionEntry entry : entries) {
            entry.snapshot(LocationSource.MANUAL); // 加载时校验省市编码和名称
            if (codes.putIfAbsent(entry.cityCode(), entry) != null)
                throw new IllegalStateException("重复地区编码 " + entry.cityCode());
            index(entry.cityName(), entry);
            if (entry.aliases() != null) entry.aliases().forEach(alias -> index(alias, entry));
        }
    }

    private void index(String name, RegionEntry entry) {
        if (name == null || name.isBlank()) throw new IllegalStateException("地区名称不能为空");
        names.computeIfAbsent(name.strip(), key -> new HashSet<>()).add(entry);
    }

    public int regionCount() {
        return codes.size();
    }

    public RegionSnapshot resolveManual(String province, String city) {
        return resolve(province, city, LocationSource.MANUAL);
    }

    public RegionSnapshot resolveGps(String province, String city) {
        return resolve(province, city, LocationSource.GPS);
    }

    public RegionSnapshot resolveProfile(String province, String city, boolean confirmed) {
        return confirmed ? resolve(province, city, LocationSource.CONFIRMED_PROFILE) : RegionSnapshot.unknown();
    }

    private RegionSnapshot resolve(String province, String city, LocationSource source) {
        if (city == null || city.isBlank()) return RegionSnapshot.unknown();
        RegionEntry match = null;
        for (RegionEntry entry : names.getOrDefault(city.strip(), Set.of())) {
            if (province != null && !province.isBlank() && !entry.provinceName().equals(province.strip())) continue;
            if (match != null) return RegionSnapshot.unknown();
            match = entry;
        }
        return match == null ? RegionSnapshot.unknown() : match.snapshot(source);
    }

    /** 仅用于后端字典编码，不能直接传入旧选择器的 code。 */
    public RegionSnapshot resolveByCode(String province, String city, LocationSource source) {
        RegionEntry entry = codes.get(city);
        if (entry == null || source == null || !entry.provinceCode().equals(province)) return RegionSnapshot.unknown();
        return entry.snapshot(source);
    }

    /** 后台统计接口校验省份编码，不改变原有地区解析规则。 */
    public boolean isKnownProvinceCode(String provinceCode) {
        if (provinceCode == null) {
            return false;
        }
        return codes.values().stream().anyMatch(entry -> entry.provinceCode().equals(provinceCode));
    }

    /** 后台统计接口根据城市编码反查省份编码。 */
    public String provinceCodeOfCity(String cityCode) {
        if (cityCode == null) {
            return null;
        }
        RegionEntry entry = codes.get(cityCode);
        return entry == null ? null : entry.provinceCode();
    }

    public RegionSnapshot selectRegion(RegionSnapshot manual, RegionSnapshot gps, RegionSnapshot profile) {
        if (valid(manual, LocationSource.MANUAL)) return manual;
        if (valid(gps, LocationSource.GPS)) return gps;
        if (valid(profile, LocationSource.CONFIRMED_PROFILE)) return profile;
        return RegionSnapshot.unknown();
    }

    private boolean valid(RegionSnapshot region, LocationSource source) {
        return region != null && region.isKnown() && region.locationSource() == source
                && region.equals(resolveByCode(region.provinceCode(), region.cityCode(), source));
    }
}
