package com.example.backend.favorite;

import com.example.backend.analytics.model.FavoriteAction;
import com.example.backend.analytics.model.OperationSource;
import com.example.backend.analytics.region.RecommendRegionService;
import com.example.backend.analytics.region.RegionSnapshot;
import com.example.backend.analytics.service.FavoriteLogService;
import com.example.backend.entity.TeaFavoriteLog;
import com.example.backend.favorite.dto.FavoriteOperationRequest;
import com.example.backend.mapper.AnalyticsPreferenceMapper;
import com.example.backend.mapper.TeaFavoriteLogMapper;
import com.example.backend.mapper.TeaFavoriteMapper.TeaSnapshot;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FavoriteLogServiceTest {
    private final TeaFavoriteLogMapper logs = mock(TeaFavoriteLogMapper.class);
    private final AnalyticsPreferenceMapper preferences = mock(AnalyticsPreferenceMapper.class);
    private final RecommendRegionService regions = mock(RecommendRegionService.class);
    private final FavoriteLogService service = new FavoriteLogService(logs,preferences,regions);

    @Test void disabledConsentDoesNotResolveLocation() {
        var context = service.prepare(1L,new FavoriteOperationRequest("123","HOME",null,null,"GPS",null,null,"wgs84"));
        assertNull(context.recommendLogId());
        assertFalse(context.region().isKnown());
        verifyNoInteractions(regions,logs);
    }

    @Test void malformedRecommendationIdIsOrdinaryFavorite() {
        when(preferences.isEnabled(1L)).thenReturn(true);
        when(regions.resolve(null,null,"UNKNOWN",null,null,null)).thenReturn(RegionSnapshot.unknown());
        var context = service.prepare(1L,new FavoriteOperationRequest("not-a-number","HOME",null,null,"UNKNOWN",null,null,null));
        assertEquals(OperationSource.HOME,context.operationSource());
        assertNull(context.recommendLogId());
    }

    @Test void removedTeaUsesPriorSnapshotAndNoAttribution() {
        var prior = new TeaFavoriteLog();
        prior.setTeaNameSnapshot("prior tea");
        prior.setCategorySnapshot("green");
        when(logs.findLastTeaSnapshot(1L,2L)).thenReturn(prior);
        when(logs.insert(any())).thenReturn(1);
        service.append(1L,2L,FavoriteAction.REMOVE,null,FavoriteLogService.Context.unknown());
        var captor = ArgumentCaptor.forClass(TeaFavoriteLog.class);
        verify(logs).insert(captor.capture());
        assertEquals("prior tea",captor.getValue().getTeaNameSnapshot());
        assertEquals("green",captor.getValue().getCategorySnapshot());
        assertNull(captor.getValue().getRecommendLogId());
    }

    @Test void failedInsertThrowsInsteadOfSilentlyDroppingEvent() {
        var tea = new TeaSnapshot();
        tea.setName("tea"); tea.setCategory("green");
        assertThrows(IllegalStateException.class,()->service.append(1L,2L,FavoriteAction.ADD,tea,FavoriteLogService.Context.unknown()));
    }
}
