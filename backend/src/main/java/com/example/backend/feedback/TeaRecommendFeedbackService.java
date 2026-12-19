package com.example.backend.feedback;

import com.example.backend.common.BizException;
import com.example.backend.mapper.TeaRecommendFeedbackMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class TeaRecommendFeedbackService {
    private final TeaRecommendFeedbackMapper mapper;

    @Transactional
    public int saveFeedback(Long userId, Long teaId, Integer feedback) {
        validateUserId(userId);
        validateTeaId(teaId);
        if (feedback == null || (feedback != 1 && feedback != -1)) {
            throw new BizException(400, "反馈类型不正确");
        }
        if (!Integer.valueOf(1).equals(mapper.findTeaEnabledForShare(teaId))) {
            throw new BizException(404, "茶叶不存在或已下架");
        }
        mapper.saveFeedback(userId, teaId, feedback);
        return feedback;
    }

    @Transactional
    public int removeFeedback(Long userId, Long teaId) {
        validateUserId(userId);
        validateTeaId(teaId);
        mapper.deleteFeedback(userId, teaId);
        return 0;
    }

    @Transactional(readOnly = true)
    public List<TeaRecommendFeedbackMapper.FeedbackRow> getFeedbackStatus(Long userId, List<Long> teaIds) {
        validateUserId(userId);
        if (teaIds == null || teaIds.isEmpty()) return List.of();
        if (teaIds.size() > 50) throw new BizException(400, "一次最多查询50款茶叶");
        teaIds.forEach(this::validateTeaId);
        return mapper.findFeedback(userId, teaIds.stream().distinct().toList());
    }

    private void validateUserId(Long userId) {
        if (userId == null || userId <= 0) throw new BizException(40101, "请先登录");
    }

    private void validateTeaId(Long teaId) {
        if (teaId == null || teaId <= 0) throw new BizException(400, "茶叶编号不正确");
    }
}
