package com.example.backend.recommend;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.backend.common.BizException;
import com.example.backend.entity.Questionnaire;
import com.example.backend.enums.FlavorPreference;
import com.example.backend.enums.InsomniaStatus;
import com.example.backend.enums.StrengthPreference;
import com.example.backend.enums.TeaPurpose;
import com.example.backend.mapper.QuestionnaireMapper;
import com.example.backend.mapper.TeaMapper;
import com.example.backend.recommend.vo.RecommendResponseVO;
import com.example.backend.recommend.vo.RecommendationVO;
import com.example.backend.security.CurrentUser;
import com.example.backend.weather.WeatherService;
import com.example.backend.weather.vo.WeatherResponse;

import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.function.IntFunction;

@Service
@AllArgsConstructor
public class RecommendService {
    private final WeatherService weatherService;
    private final TeaMapper teaMapper;
    private final QuestionnaireMapper questionnaireMapper;
    private final ObjectMapper objectMapper;

    /**
     * 根据当前天气和当前用户的问卷偏好，生成最多三条茶叶推荐。
     * 游客按天气推荐，登录用户同时使用已有问卷和推荐反馈。
     *
     * @param city 前端传来的城市名称，可为空
     * @param longitude 前端传来的经度，可为空；有值时必须与 latitude 同时存在
     * @param latitude 前端传来的纬度，可为空；有值时必须与 longitude 同时存在
     * @return 天气、是否个性化以及推荐茶叶列表
     */
    public RecommendResponseVO recommend(String city, BigDecimal longitude, BigDecimal latitude) {
        return recommend(city, longitude, latitude, List.of());
    }

    static List<Long> normalizeExclusions(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        var distinct = new LinkedHashSet<Long>();
        for (Long id : ids) {
            if (id == null || id <= 0) throw new BizException(400, "排除的茶叶 ID 必须为正整数");
            distinct.add(id);
            if (distinct.size() > 100) throw new BizException(400, "最多排除 100 款茶，请重新开启一轮");
        }
        return List.copyOf(distinct);
    }

    public RecommendResponseVO recommend(String city, BigDecimal longitude, BigDecimal latitude,
                                         List<Long> excludeTeaIds) {
        List<Long> exclusions = normalizeExclusions(excludeTeaIds);
        WeatherResponse weather = trustedWeather(city, longitude, latitude);
        // 一次推荐只判定一次，避免推荐理由与响应标记在缓存过期边界上不一致。
        boolean weatherReliable = weather != null && weatherService.isUsableForChat(weather);
        Long userId = CurrentUser.idOrNull();
        Questionnaire questionnaire = findCurrentQuestionnaire(userId);
        boolean personalized = questionnaire != null;

        String flavor = personalized ? labelFor(questionnaire.getFlavorPreference(),
                code -> FlavorPreference.fromCode(code).getLabel()) : null;
        String purpose = personalized ? labelFor(questionnaire.getPurpose(),
                code -> TeaPurpose.fromCode(code).getLabel()) : null;
        String strength = personalized ? labelFor(questionnaire.getStrengthPreference(),
                code -> StrengthPreference.fromCode(code).getLabel()) : null;
        var builder = new RecommendationReasonBuilder(objectMapper, userId != null,
                weatherReliable ? weather : null, flavor, purpose, strength);

        var candidates = teaMapper.selectHomeTea(
                        userId, weatherReliable ? weather.climateTag() : null,
                        purpose, flavor, strength,
                        questionnaire == null ? null : questionnaire.getConstitutionType(),
                        personalized && Integer.valueOf(InsomniaStatus.EASY.getCode()).equals(questionnaire.getInsomnia()),
                        exclusions);
        List<RecommendationVO> recommendations = candidates.stream()
                .limit(3)
                .map(builder::build)
                .toList();

        return new RecommendResponseVO(weather, personalized, recommendations, weatherReliable, candidates.size() > 3);
    }

    /** 历史问卷字段缺失或编码已失效时，只忽略该项。 */
    private static String labelFor(Integer code, IntFunction<String> lookup) {
        if (code == null) return null;
        try {
            return lookup.apply(code);
        } catch (IllegalArgumentException unknownCode) {
            return null;
        }
    }

    /** 天气只是推荐依据之一；意外故障时退回无天气推荐，坐标校验错误仍正常返回给调用方。 */
    private WeatherResponse trustedWeather(String city, BigDecimal longitude, BigDecimal latitude) {
        try {
            return weatherService.getWeather(city, longitude, latitude);
        } catch (BizException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /**
     * 读取当前登录用户已经保存的问卷。
     * 游客没有用户 ID，因此返回 null。
     *
     * @return 当前用户的问卷；游客或未填写时返回 null
     */
    private Questionnaire findCurrentQuestionnaire(Long userId) {
        if (userId == null) {
            return null;
        }
        return questionnaireMapper.selectOne(
                new LambdaQueryWrapper<Questionnaire>()
                        .eq(Questionnaire::getUserId, userId)
        );
    }
}
