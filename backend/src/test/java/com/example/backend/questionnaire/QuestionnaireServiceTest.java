package com.example.backend.questionnaire;

import com.example.backend.common.BizException;
import com.example.backend.entity.Questionnaire;
import com.example.backend.mapper.QuestionnaireMapper;
import com.example.backend.point.PointService;
import com.example.backend.questionnaire.dto.QuestionnaireSubmitRequest;
import com.example.backend.questionnaire.vo.QuestionnaireVO;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class QuestionnaireServiceTest {
    private static final Long USER_ID = 7L;
    private static final QuestionnaireSubmitRequest REQUEST =
            new QuestionnaireSubmitRequest(1, 2, 0, 4, 1);

    private final QuestionnaireMapper questionnaireMapper = mock(QuestionnaireMapper.class);
    private final PointService pointService = mock(PointService.class);
    private final QuestionnaireService service =
            new QuestionnaireService(questionnaireMapper, pointService);

    @Test
    void firstSubmissionLocksUserThenReadsInsertsAndRewards() {
        when(questionnaireMapper.lockUser(USER_ID)).thenReturn(USER_ID);
        when(questionnaireMapper.selectByUserId(USER_ID)).thenReturn(null);
        when(questionnaireMapper.insert(any(Questionnaire.class))).thenReturn(1);

        QuestionnaireVO result = service.submit(USER_ID, REQUEST);

        ArgumentCaptor<Questionnaire> saved = ArgumentCaptor.forClass(Questionnaire.class);
        InOrder order = inOrder(questionnaireMapper, pointService);
        order.verify(questionnaireMapper).lockUser(USER_ID);
        order.verify(questionnaireMapper).selectByUserId(USER_ID);
        order.verify(questionnaireMapper).insert(saved.capture());
        order.verify(pointService).rewardFirstQuestionnaire(USER_ID);
        order.verifyNoMoreInteractions();

        assertThat(saved.getValue().getId()).isNull();
        assertThat(saved.getValue().getUserId()).isEqualTo(USER_ID);
        assertThat(saved.getValue().getPurpose()).isEqualTo(REQUEST.purpose());
        assertThat(saved.getValue().getConstitutionType()).isEqualTo(REQUEST.constitutionType());
        assertThat(saved.getValue().getInsomnia()).isEqualTo(REQUEST.insomnia());
        assertThat(saved.getValue().getFlavorPreference()).isEqualTo(REQUEST.flavorPreference());
        assertThat(saved.getValue().getStrengthPreference()).isEqualTo(REQUEST.strengthPreference());
        assertThat(saved.getValue().getUpdatedAt()).isNotNull();
        assertThat(result.purpose()).isEqualTo(REQUEST.purpose());
        assertThat(result.constitutionType()).isEqualTo(REQUEST.constitutionType());
        assertThat(result.insomnia()).isEqualTo(REQUEST.insomnia());
        assertThat(result.flavorPreference()).isEqualTo(REQUEST.flavorPreference());
        assertThat(result.strengthPreference()).isEqualTo(REQUEST.strengthPreference());
        assertThat(result.updatedAt()).isEqualTo(saved.getValue().getUpdatedAt());
        verify(questionnaireMapper, never()).updateById(any(Questionnaire.class));
    }

    @Test
    void existingQuestionnaireIsUpdatedWithoutReward() {
        LocalDateTime originallyUpdatedAt = LocalDateTime.of(2026, 1, 1, 9, 0);
        Questionnaire existing = new Questionnaire();
        existing.setId(21L);
        existing.setUserId(USER_ID);
        existing.setPurpose(0);
        existing.setConstitutionType(0);
        existing.setInsomnia(0);
        existing.setFlavorPreference(0);
        existing.setStrengthPreference(0);
        existing.setUpdatedAt(originallyUpdatedAt);
        when(questionnaireMapper.lockUser(USER_ID)).thenReturn(USER_ID);
        when(questionnaireMapper.selectByUserId(USER_ID)).thenReturn(existing);
        when(questionnaireMapper.updateById(existing)).thenReturn(1);

        QuestionnaireVO result = service.submit(USER_ID, REQUEST);

        InOrder order = inOrder(questionnaireMapper);
        order.verify(questionnaireMapper).lockUser(USER_ID);
        order.verify(questionnaireMapper).selectByUserId(USER_ID);
        order.verify(questionnaireMapper).updateById(existing);
        order.verifyNoMoreInteractions();

        assertThat(existing.getId()).isEqualTo(21L);
        assertThat(existing.getUserId()).isEqualTo(USER_ID);
        assertThat(existing.getPurpose()).isEqualTo(REQUEST.purpose());
        assertThat(existing.getConstitutionType()).isEqualTo(REQUEST.constitutionType());
        assertThat(existing.getInsomnia()).isEqualTo(REQUEST.insomnia());
        assertThat(existing.getFlavorPreference()).isEqualTo(REQUEST.flavorPreference());
        assertThat(existing.getStrengthPreference()).isEqualTo(REQUEST.strengthPreference());
        assertThat(existing.getUpdatedAt()).isAfter(originallyUpdatedAt);
        assertThat(result.purpose()).isEqualTo(REQUEST.purpose());
        assertThat(result.constitutionType()).isEqualTo(REQUEST.constitutionType());
        assertThat(result.insomnia()).isEqualTo(REQUEST.insomnia());
        assertThat(result.flavorPreference()).isEqualTo(REQUEST.flavorPreference());
        assertThat(result.strengthPreference()).isEqualTo(REQUEST.strengthPreference());
        assertThat(result.updatedAt()).isEqualTo(existing.getUpdatedAt());
        verify(questionnaireMapper, never()).insert(any(Questionnaire.class));
        verifyNoInteractions(pointService);
    }

    @Test
    void missingUserFailsBeforeReadingOrWritingQuestionnaire() {
        when(questionnaireMapper.lockUser(USER_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.submit(USER_ID, REQUEST))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(404);
                    assertThat(exception).hasMessage("用户不存在");
                });

        verify(questionnaireMapper).lockUser(USER_ID);
        verifyNoMoreInteractions(questionnaireMapper);
        verifyNoInteractions(pointService);
    }

    @Test
    void rewardFailureIsPropagated() {
        IllegalStateException failure = new IllegalStateException("首次问卷奖励失败");
        when(questionnaireMapper.lockUser(USER_ID)).thenReturn(USER_ID);
        when(questionnaireMapper.selectByUserId(USER_ID)).thenReturn(null);
        when(questionnaireMapper.insert(any(Questionnaire.class))).thenReturn(1);
        doThrow(failure).when(pointService).rewardFirstQuestionnaire(USER_ID);

        assertThatThrownBy(() -> service.submit(USER_ID, REQUEST)).isSameAs(failure);

        InOrder order = inOrder(questionnaireMapper, pointService);
        order.verify(questionnaireMapper).lockUser(USER_ID);
        order.verify(questionnaireMapper).selectByUserId(USER_ID);
        order.verify(questionnaireMapper).insert(any(Questionnaire.class));
        order.verify(pointService).rewardFirstQuestionnaire(USER_ID);
        order.verifyNoMoreInteractions();
        verify(questionnaireMapper, never()).updateById(any(Questionnaire.class));
    }
}
