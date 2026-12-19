package com.example.backend.analytics.region;

import java.util.Objects;

/** 只保存行为发生时的省市，不保存坐标。 */
public record RegionSnapshot(String provinceCode, String provinceName, String cityCode,
                             String cityName, LocationSource locationSource) {
    public static final String UNKNOWN_CODE = "UNKNOWN";
    public static final String UNKNOWN_NAME = "未知地区";

    public RegionSnapshot {
        Objects.requireNonNull(locationSource);
        if (locationSource == LocationSource.UNKNOWN) {
            provinceCode = cityCode = UNKNOWN_CODE;
            provinceName = cityName = UNKNOWN_NAME;
        } else if (provinceCode == null || !provinceCode.matches("[0-9]{2}0000")
                || cityCode == null || !cityCode.matches("[0-9]{6}")
                || !cityCode.startsWith(provinceCode.substring(0, 2))
                || provinceName == null || provinceName.isBlank() || UNKNOWN_NAME.equals(provinceName)
                || cityName == null || cityName.isBlank() || UNKNOWN_NAME.equals(cityName)) {
            throw new IllegalArgumentException("地区编码或名称无效");
        }
    }

    public static RegionSnapshot unknown() {
        return new RegionSnapshot(UNKNOWN_CODE, UNKNOWN_NAME, UNKNOWN_CODE, UNKNOWN_NAME, LocationSource.UNKNOWN);
    }

    public boolean isKnown() {
        return locationSource != LocationSource.UNKNOWN;
    }

    public String displayName() {
        return provinceName.equals(cityName) ? provinceName : provinceName + "·" + cityName;
    }
}
