package com.example.backend.analytics.region;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static com.example.backend.analytics.region.LocationSource.*;

class RegionResolverTest {
    private static final RegionResolver resolver;
    static {
        try {
            resolver = new RegionResolver(JsonMapper.builder().build());
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Test void dictionary() {
        assertTrue(resolver.regionCount() >= 369);
    }

    @Test void manual() {
        var region = resolver.resolveManual("江苏省", " 苏州市 ");
        assertEquals("江苏省·苏州市", region.displayName());
        assertEquals("320500", region.cityCode());
        assertEquals(MANUAL, region.locationSource());
    }

    @Test void gps() {
        var region = resolver.resolveGps(null, "广州市");
        assertEquals("440100", region.cityCode());
        assertEquals(GPS, region.locationSource());
    }

    @Test void municipalities() {
        for (String name : List.of("北京市", "上海市", "天津市", "重庆市"))
            assertEquals(name, resolver.resolveManual(name, name).displayName());
    }

    @Test void defaultBeijing() {
        assertFalse(resolver.resolveProfile(null, "北京市", false).isKnown());
    }

    @Test void confirmedBeijing() {
        assertEquals(CONFIRMED_PROFILE, resolver.resolveProfile(null, "北京市", true).locationSource());
    }

    @Test void provinceMismatch() {
        assertFalse(resolver.resolveManual("广东省", "苏州市").isKnown());
    }

    @Test void noGuessing() {
        for (String name : List.of("当前位置", "苏", "未知地区", "不存在的城市"))
            assertEquals(RegionSnapshot.unknown(), resolver.resolveGps(null, name));
    }

    @Test void blank() {
        assertFalse(resolver.resolveManual(null, null).isKnown());
        assertFalse(resolver.resolveGps(null, " ").isKnown());
    }

    @Test void conflictingLegacyCodes() {
        var cities = List.of("乌鲁木齐市","克拉玛依市","吐鲁番市","哈密市","石河子市","阿拉尔市","五家渠市","北屯市");
        assertEquals(List.of("650100","650200","650400","650500","659001","659002","659004","659005"),
                cities.stream().map(c -> resolver.resolveManual("新疆维吾尔自治区", c).cityCode()).toList());
    }

    @Test void ambiguousName() {
        var other = new RegionResolver(List.of(
                new RegionResolver.RegionEntry("320000","甲省","320100","同名市",List.of()),
                new RegionResolver.RegionEntry("440000","乙省","440100","同名市",List.of())));
        assertFalse(other.resolveGps(null,"同名市").isKnown());
        assertEquals("440100", other.resolveManual("乙省","同名市").cityCode());
    }

    @Test void aliases() {
        assertEquals("延边朝鲜族自治州", resolver.resolveManual("吉林省","延边朝鲜族自治州市").cityName());
        assertEquals("429021", resolver.resolveManual("湖北省","神农架市").cityCode());
    }

    @Test void preferManual() {
        var manual = resolver.resolveManual(null, "苏州市");
        assertEquals(manual, resolver.selectRegion(manual, resolver.resolveGps(null,"广州市"), null));
    }

    @Test void fallbackGps() {
        var gps = resolver.resolveGps(null, "广州市");
        assertEquals(gps, resolver.selectRegion(RegionSnapshot.unknown(), gps, null));
    }

    @Test void fallbackProfile() {
        var profile = resolver.resolveProfile(null, "广州市", true);
        assertEquals(profile, resolver.selectRegion(null, null, profile));
        assertFalse(resolver.selectRegion(null, null, null).isKnown());
    }

    @Test void rejectWrongCode() {
        assertFalse(resolver.resolveByCode("440000","320500",MANUAL).isKnown());
        assertThrows(IllegalArgumentException.class, () -> new RegionSnapshot("440000","广东省","320500","苏州市",GPS));
    }

    @Test void rejectDuplicateCodes() {
        var entry = new RegionResolver.RegionEntry("320000","甲省","320100","甲市",List.of());
        assertThrows(IllegalStateException.class, () -> new RegionResolver(List.of(entry,entry)));
    }

    @Test void rejectForgedSnapshot() {
        var wrong = new RegionSnapshot("650000","新疆维吾尔自治区","650100","石河子市",MANUAL);
        assertFalse(resolver.selectRegion(wrong, null, null).isKnown());
    }
}
