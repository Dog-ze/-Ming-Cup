package com.example.backend.questionnaire;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.backend.common.BizException;
import com.example.backend.entity.Questionnaire;
import com.example.backend.mapper.QuestionnaireMapper;
import com.example.backend.questionnaire.dto.QuestionnaireSubmitRequest;
import com.example.backend.questionnaire.vo.QuestionnaireVO;
import com.example.backend.point.PointService;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@AllArgsConstructor
public class QuestionnaireService {
    private final QuestionnaireMapper questionnaireMapper;
    private final PointService pointService;

    /**
     * 提交、保存问卷
     * @param userId
     * @param request
     * @return
     */
    @Transactional
    public QuestionnaireVO submit(Long userId, QuestionnaireSubmitRequest request) {
        // 先锁用户行，同一用户的问卷写入因此串行执行。
        // 锁顺序约定：user -> user_point_account -> user_point_transaction。
        Long lockedUserId = questionnaireMapper.lockUser(userId);
        if (lockedUserId == null) {
            throw new BizException(404, "用户不存在");
        }

        // 必须是取得用户锁后的第一条普通读：此读建立的快照能看到前一个提交的问卷。
        // 不对问卷行使用 FOR UPDATE：不存在的唯一索引记录会加间隙锁，不同用户同时
        // 首次提交时，各自的间隙锁会与新插入的插入意向锁形成死锁。
        Questionnaire questionnaire = questionnaireMapper.selectByUserId(userId);

        boolean creating = questionnaire == null;
        if (creating) {
            questionnaire = new Questionnaire();
            questionnaire.setUserId(userId);
        }

        questionnaire.setPurpose(request.purpose());
        questionnaire.setConstitutionType(request.constitutionType());
        questionnaire.setInsomnia(request.insomnia());
        questionnaire.setFlavorPreference(request.flavorPreference());
        questionnaire.setStrengthPreference(request.strengthPreference());
        questionnaire.setUpdatedAt(LocalDateTime.now());

        if (creating) {
            questionnaireMapper.insert(questionnaire);
            pointService.rewardFirstQuestionnaire(userId);
        } else {
            questionnaireMapper.updateById(questionnaire);
        }

        return QuestionnaireVO.from(questionnaire);
    }

    /**
     * 获取已填写的问卷
     * @param userId
     * @return
     */
    public QuestionnaireVO getByUserId(Long userId) {
        Questionnaire questionnaire = questionnaireMapper.selectOne(
                new LambdaQueryWrapper<Questionnaire>()
                        .eq(Questionnaire::getUserId, userId)
        );
        return QuestionnaireVO.from(questionnaire);
    }
}
