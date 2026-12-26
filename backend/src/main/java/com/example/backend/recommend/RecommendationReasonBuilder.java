package com.example.backend.recommend;

import com.example.backend.mapper.TeaMapper.HomeTea;
import com.example.backend.recommend.vo.RecommendationReasonVO;
import com.example.backend.recommend.vo.RecommendationVO;
import com.example.backend.weather.vo.WeatherResponse;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

import static com.example.backend.recommend.RecommendationReasonType.*;

/** 每次请求创建一次。weather 只接收通过可靠性检查的天气。 */
record RecommendationReasonBuilder(ObjectMapper mapper, boolean signedIn, WeatherResponse weather,
                                   String flavor, String purpose, String strength) {
    RecommendationVO build(HomeTea tea) {
        var details = new ArrayList<RecommendationReasonVO>();
        var flavors = readTags(tea.getFlavorTags());
        Integer temp = tea.getBrewTemp();
        Integer time = tea.getBrewTime();
        if (temp != null && (temp < 1 || temp > 100)) temp = null;
        if (time != null && time < 1) time = null;

        if (signedIn && Integer.valueOf(1).equals(tea.getFeedback())) {
            details.add(POSITIVE_FEEDBACK.detail("你曾对这款茶标记感兴趣。"));
        }
        if (signedIn && flavor != null && tea.getFlavorPoints() > 0) {
            details.add(FLAVOR_MATCH.detail("这款茶符合你在问卷中选择的「" + flavor + "」口味。"));
        }
        if (weather != null && tea.getWeatherPoints() > 0) {
            details.add(WEATHER_MATCH.detail("当前天气" + climate() + "，符合这款茶的推荐条件。"));
        }
        if (signedIn && strength != null && tea.getStrengthPoints() > 0) {
            details.add(STRENGTH_MATCH.detail("这款茶的建议浓度与你偏好的「" + strength + "」一致。"));
        }
        if (signedIn && purpose != null && tea.getPurposePoints() > 0) {
            details.add(PURPOSE_MATCH.detail("这款茶的标签与你选择的饮茶目的「" + purpose + "」相符。"));
        }

        // 旧客户端仍读取 reason，沿用风味、冲泡、天气和偏好的文字摘要。
        var parts = new ArrayList<String>();
        if (tea.getCategory() != null && !tea.getCategory().isBlank()) parts.add(tea.getCategory());
        if (!flavors.isEmpty()) parts.add("风味：" + String.join("、", flavors.stream().limit(3).toList()));
        if (temp != null) parts.add("建议用" + temp + "℃水冲泡");
        if (time != null) parts.add("浸泡" + time + "秒");
        if (weather == null) {
            parts.add("暂未获取到可靠天气");
        } else if (flavors.isEmpty() && temp == null && weather.city() != null
                && weather.temperature() != null && weather.humidity() != null) {
            parts.add("今天" + weather.city() + " " + weather.temperature() + "°C、湿度 "
                    + weather.humidity() + "%，天气" + climate());
        }
        for (var detail : details) parts.add(detail.description().replaceFirst("。$", ""));
        String reason = parts.isEmpty() ? "今日茶建议。" : String.join("；", parts) + "。";
        return new RecommendationVO(tea.getId(), tea.getName(), tea.getCategory(), tea.getImageUrl(),
                tea.getRankScore(), reason, null, temp, time, flavors,
                details.stream().map(RecommendationReasonVO::code).toList(), List.copyOf(details));
    }

    private List<String> readTags(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            var tags = mapper.readValue(json, List.class);
            if (tags == null) return List.of();
            List<?> values = tags;
            return values.stream().filter(String.class::isInstance).map(String.class::cast)
                    .map(String::strip).filter(s -> !s.isEmpty()).distinct().toList();
        } catch (JacksonException ignored) {
            return List.of();
        }
    }

    private String climate() {
        return switch (String.valueOf(weather.climateTag())) {
            case "hot_humid" -> "闷热潮湿";
            case "hot" -> "炎热";
            case "cold" -> "偏冷";
            case "mild" -> "温和";
            default -> "适宜";
        };
    }
}
