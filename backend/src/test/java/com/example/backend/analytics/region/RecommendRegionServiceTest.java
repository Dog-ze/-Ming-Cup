package com.example.backend.analytics.region;

import com.example.backend.location.LocationService;
import com.example.backend.pairing.amap.AmapCoordinateConverter;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecommendRegionServiceTest {
    private final LocationService location = mock(LocationService.class);
    private final AmapCoordinateConverter converter = new AmapCoordinateConverter();
    private final RegionResolver resolver;
    private final RecommendRegionService service;
    private final com.example.backend.mapper.UserMapper users = mock(com.example.backend.mapper.UserMapper.class);
    @org.junit.jupiter.api.AfterEach void clear() { com.example.backend.security.CurrentUser.clear(); }

    RecommendRegionServiceTest() throws Exception {
        resolver = new RegionResolver(JsonMapper.builder().build());
        service = new RecommendRegionService(resolver, location, converter, users);
    }

    @Test void manualUsesValidatedProvinceAndCityNotGeocoding() {
        assertEquals("320500", service.resolve("江苏省", "苏州市", "MANUAL", null, null, null).cityCode());
        assertFalse(service.resolve("广东省", "苏州市", "MANUAL", null, null, null).isKnown());
        verifyNoInteractions(location);
    }

    @Test void gpsUsesServerResolvedCityAndConvertsWgs84() {
        var longitude = new BigDecimal("120.6");
        var latitude = new BigDecimal("31.3");
        var converted = converter.toGcj02(longitude, latitude, "wgs84");
        when(location.reverseGeocode(converted.longitude(), converted.latitude())).thenReturn("苏州市");
        var region = service.resolve("广东省", "广州市", "GPS", longitude, latitude, "wgs84");
        assertEquals("320500", region.cityCode());
        assertEquals(LocationSource.GPS, region.locationSource());
        verify(location).reverseGeocode(converted.longitude(), converted.latitude());
    }

    @Test void defaultsAndInvalidGpsRemainUnknownWithoutGeocoding() {
        assertFalse(service.resolve(null, "北京市", "UNKNOWN", null, null, null).isKnown());
        assertFalse(service.resolve(null, "北京市", "GPS", null, null, "gcj02").isKnown());
        assertFalse(service.resolve(null, "北京市", "GPS", BigDecimal.valueOf(181), BigDecimal.ONE, "gcj02").isKnown());
        assertFalse(service.resolve(null, "北京市", "GPS", BigDecimal.ONE, BigDecimal.ONE, "unknown").isKnown());
        verifyNoInteractions(location);
    }

    @Test void gpsFailureDoesNotGuessFromClientCity() {
        var longitude = BigDecimal.valueOf(120);
        var latitude = BigDecimal.valueOf(31);
        when(location.reverseGeocode(longitude, latitude)).thenThrow(new IllegalStateException("offline"));
        assertEquals(RegionSnapshot.unknown(),
                service.resolve("江苏省", "苏州市", "GPS", longitude, latitude, "gcj02"));
    }

    @Test void confirmedProfileUsesCityDictionaryWithoutGeocoding() {
        assertFalse(service.resolve(null, "泉州市", "CONFIRMED_PROFILE", null, null, null).isKnown());
        com.example.backend.security.CurrentUser.set(1L);
        var user = new com.example.backend.entity.User();
        user.setCity("泉州市");
        when(users.selectById(1L)).thenReturn(user);
        assertFalse(service.resolve(null, "泉州市", "CONFIRMED_PROFILE", null, null, null).isKnown());
        user.setConfirmedProvinceCode("350000");
        user.setConfirmedCityCode("350500");
        var region = service.resolve(null, "泉州市", "CONFIRMED_PROFILE", null, null, null);
        assertEquals("350500", region.cityCode());
        assertEquals(LocationSource.CONFIRMED_PROFILE, region.locationSource());
        assertFalse(service.resolve("广东省", "泉州市", "CONFIRMED_PROFILE", null, null, null).isKnown());
        verifyNoInteractions(location);
    }
}
