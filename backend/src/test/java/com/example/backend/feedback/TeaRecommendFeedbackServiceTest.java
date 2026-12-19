package com.example.backend.feedback;

import com.example.backend.common.BizException;
import com.example.backend.mapper.TeaRecommendFeedbackMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TeaRecommendFeedbackServiceTest {
    private final TeaRecommendFeedbackMapper mapper = mock(TeaRecommendFeedbackMapper.class);
    private final TeaRecommendFeedbackService service = new TeaRecommendFeedbackService(mapper);
    @Test void savesAndSwitchesFeedback() {
        when(mapper.findTeaEnabledForShare(10L)).thenReturn(1);
        assertEquals(1, service.saveFeedback(1L, 10L, 1));
        assertEquals(-1, service.saveFeedback(1L, 10L, -1));
        verify(mapper).saveFeedback(1L, 10L, 1);
        verify(mapper).saveFeedback(1L, 10L, -1);
    }
    @Test void rejectsInvalidFeedbackAndIds() {
        assertThrows(BizException.class, () -> service.saveFeedback(1L, 10L, 0));
        assertThrows(BizException.class, () -> service.saveFeedback(1L, 10L, null));
        assertThrows(BizException.class, () -> service.removeFeedback(null, 10L));
        assertThrows(BizException.class, () -> service.removeFeedback(1L, -1L));
        verifyNoInteractions(mapper);
    }
    @Test void rejectsDisabledTea() {
        when(mapper.findTeaEnabledForShare(10L)).thenReturn(0);
        assertThrows(BizException.class, () -> service.saveFeedback(1L, 10L, 1));
        verify(mapper, never()).saveFeedback(anyLong(), anyLong(), anyInt());
    }
    @Test void cancelsAndQueriesOnlyCurrentUser() {
        when(mapper.findFeedback(1L, List.of(10L, 20L))).thenReturn(List.of());
        assertEquals(0, service.removeFeedback(1L, 10L));
        assertTrue(service.getFeedbackStatus(1L, List.of(10L, 20L, 10L)).isEmpty());
        assertTrue(service.getFeedbackStatus(1L, List.of()).isEmpty());
        verify(mapper).deleteFeedback(1L, 10L);
        verify(mapper).findFeedback(1L, List.of(10L, 20L));
        verifyNoMoreInteractions(mapper);
    }
}
