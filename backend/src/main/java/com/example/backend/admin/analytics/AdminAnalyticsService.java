package com.example.backend.admin.analytics;

import com.example.backend.admin.analytics.dto.AnalyticsQuery;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.CategoryRow;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.ConversionRow;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.FavSummary;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.FavTrendRow;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.Filter;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.RecSummary;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.RecTrendRow;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.RegionRow;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.TeaRow;
import com.example.backend.admin.analytics.vo.AdminAnalyticsVO;
import com.example.backend.admin.user.vo.AdminPageVO;
import com.example.backend.analytics.region.RegionResolver;
import com.example.backend.analytics.region.RegionSnapshot;
import com.example.backend.common.BizException;
import com.example.backend.analytics.service.AnalyticsCaptureMonitor;
import org.springframework.beans.factory.annotation.Value;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.function.Function;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminAnalyticsService {
    @Value("${app.analytics.min-sample-users:1}")
    private int minSampleUsers = 1;
    private static final int MAX_RANGE_DAYS = 90;
    private static final LocalDate MIN_DATE = LocalDate.of(1000, 1, 1);
    private static final LocalDate MAX_DATE = LocalDate.of(9999, 12, 31);
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> RANKING_SORTS = Set.of("recommendUsers", "favoriteUsers");
    private static final Set<String> CONVERSION_SORTS = Set.of("conversionRate", "convertedUsers", "recommendUsers");

    private final AdminAnalyticsMapper mapper;
    private final RegionResolver regionResolver;
    private final Clock dashboardClock;
    private final AnalyticsCaptureMonitor captureMonitor;

    @jakarta.annotation.PostConstruct
    void validateThreshold() {
        if (minSampleUsers < 1) throw new IllegalArgumentException("analytics min sample must be positive");
    }

    private record Base(
            LocalDate startDate, LocalDate endDate,
            LocalDate endExclusiveDate,
            LocalDateTime startAt, LocalDateTime endExclusiveAt,
            String provinceCode, String cityCode,
            long page, long pageSize, long offset
    ) {
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AdminAnalyticsVO.Overview overview(AnalyticsQuery query) {
        Base base = normalize(query);
        Filter filter = filter(base);
        RecSummary rec = mapper.selectRecSummary(filter);
        FavSummary fav = mapper.selectFavSummary(filter);

        boolean insufficient = !conversionVisible(rec.recommendUsers(), rec.convertedUsers());
        Long convertedUsers = insufficient ? null : rec.convertedUsers();
        BigDecimal conversionRate = insufficient ? null : rate(rec.convertedUsers(), rec.recommendUsers());
        return new AdminAnalyticsVO.Overview(
                base.startDate(), base.endDate(), base.provinceCode(), base.cityCode(),
                visibleValue(rec.recommendUsers()), visible(rec.recommendUsers()) ? rec.recommendCount() : null,
                visibleValue(fav.favoriteUsers()), visible(fav.favoriteUsers()) ? fav.validFavoriteCount() : null,
                visible(fav.cancelUsers()) ? fav.cancelFavoriteCount() : null,
                convertedUsers, conversionRate, insufficient, observationPending(base.endDate()),
                minSampleUsers, captureMonitor.failedRequestsSinceStartup()
        );
    }

    public AdminPageVO<AdminAnalyticsVO.RegionRow> regions(AnalyticsQuery query) {
        Base base = normalize(query);
        String level = normalizeLevel(query.level());
        String sortBy = normalizeSort(query.sortBy(), RANKING_SORTS, "recommendUsers");
        boolean desc = isDescending(query.sortOrder());
        Filter filter = filter(base);

        List<RegionRow> rows = "province".equals(level)
                ? mapper.selectProvinceRegionRows(filter)
                : mapper.selectCityRegionRows(filter);

        boolean hideRecommend = rows.stream().anyMatch(row -> !visible(row.recommendUsers()));
        boolean hideFavorite = rows.stream().anyMatch(row -> !visible(row.favoriteUsers()));
        boolean hideCancel = rows.stream().anyMatch(row -> !visible(row.cancelUsers()));
        Comparator<RegionRow> tie = Comparator
                .comparing(RegionRow::provinceCode, Comparator.nullsLast(String::compareTo))
                .thenComparing(RegionRow::cityCode, Comparator.nullsLast(String::compareTo));
        Comparator<RegionRow> comparator = nullsLast(row -> ("favoriteUsers".equals(sortBy) ? hideFavorite : hideRecommend) ? null : visibleRegionValue(row, sortBy), desc, tie);

        List<RegionRow> visible = rows.stream()
                .filter(row -> (!hideRecommend && row.recommendUsers() >= minSampleUsers)
                        || (!hideFavorite && row.favoriteUsers() >= minSampleUsers))
                .sorted(comparator)
                .toList();

        List<AdminAnalyticsVO.RegionRow> page = page(visible, base).stream()
                .map(row -> toRegionRow(row, hideRecommend, hideFavorite, hideCancel))
                .toList();
        return new AdminPageVO<>(page, base.page(), base.pageSize(), visible.size());
    }

    public AdminPageVO<AdminAnalyticsVO.TeaRow> teaRanking(AnalyticsQuery query) {
        Base base = normalize(query);
        String sortBy = normalizeSort(query.sortBy(), RANKING_SORTS, "recommendUsers");
        boolean desc = isDescending(query.sortOrder());

        List<TeaRow> rows = mapper.selectTeaRows(filter(base));
        boolean hideRecommend = rows.stream().anyMatch(row -> !visible(row.recommendUsers()));
        boolean hideFavorite = rows.stream().anyMatch(row -> !visible(row.favoriteUsers()));
        Comparator<TeaRow> tie = Comparator.comparing(TeaRow::teaId, Comparator.nullsLast(Long::compareTo));
        Comparator<TeaRow> comparator = nullsLast(row -> ("favoriteUsers".equals(sortBy) ? hideFavorite : hideRecommend) ? null : visibleTeaValue(row, sortBy), desc, tie);

        List<TeaRow> visible = rows.stream()
                .filter(row -> (!hideRecommend && row.recommendUsers() >= minSampleUsers)
                        || (!hideFavorite && row.favoriteUsers() >= minSampleUsers))
                .sorted(comparator)
                .toList();

        List<AdminAnalyticsVO.TeaRow> page = page(visible, base).stream()
                .map(row -> toTeaRow(row, hideRecommend, hideFavorite))
                .toList();
        return new AdminPageVO<>(page, base.page(), base.pageSize(), visible.size());
    }

    public AdminPageVO<AdminAnalyticsVO.CategoryRow> categoryRanking(AnalyticsQuery query) {
        Base base = normalize(query);
        String sortBy = normalizeSort(query.sortBy(), RANKING_SORTS, "recommendUsers");
        boolean desc = isDescending(query.sortOrder());

        List<CategoryRow> rows = mapper.selectCategoryRows(filter(base));
        boolean hideRecommend = rows.stream().anyMatch(row -> !visible(row.recommendUsers()));
        boolean hideFavorite = rows.stream().anyMatch(row -> !visible(row.favoriteUsers()));
        Comparator<CategoryRow> tie = Comparator.comparing(CategoryRow::category,
                Comparator.nullsLast(String::compareTo));
        Comparator<CategoryRow> comparator = nullsLast(row -> ("favoriteUsers".equals(sortBy) ? hideFavorite : hideRecommend) ? null : visibleCategoryValue(row, sortBy), desc, tie);

        List<CategoryRow> visible = rows.stream()
                .filter(row -> (!hideRecommend && row.recommendUsers() >= minSampleUsers)
                        || (!hideFavorite && row.favoriteUsers() >= minSampleUsers))
                .sorted(comparator)
                .toList();

        List<AdminAnalyticsVO.CategoryRow> page = page(visible, base).stream()
                .map(row -> toCategoryRow(row, hideRecommend, hideFavorite))
                .toList();
        return new AdminPageVO<>(page, base.page(), base.pageSize(), visible.size());
    }

    public AdminPageVO<AdminAnalyticsVO.ConversionRow> conversion(AnalyticsQuery query) {
        Base base = normalize(query);
        String sortBy = normalizeSort(query.sortBy(), CONVERSION_SORTS, "conversionRate");
        boolean desc = isDescending(query.sortOrder());

        List<ConversionRow> candidates = mapper.selectConversionRows(filter(base));
        if (candidates.stream().anyMatch(row -> !conversionVisible(row.recommendUsers(), row.convertedUsers()))) {
            return new AdminPageVO<>(List.of(), base.page(), base.pageSize(), 0);
        }
        List<ConversionRow> visible = candidates.stream()
                .filter(row -> row.recommendUsers() >= minSampleUsers)
                .toList();
        Comparator<ConversionRow> tie = Comparator.comparing(ConversionRow::teaId,
                Comparator.nullsLast(Long::compareTo));
        Comparator<ConversionRow> comparator = switch (sortBy) {
            case "convertedUsers" -> nullsLast(ConversionRow::convertedUsers, desc, tie);
            case "recommendUsers" -> nullsLast(ConversionRow::recommendUsers, desc, tie);
            default -> nullsLast(row -> rate(row.convertedUsers(), row.recommendUsers()), desc, tie);
        };

        List<ConversionRow> sorted = visible.stream().sorted(comparator).toList();
        List<AdminAnalyticsVO.ConversionRow> page = page(sorted, base).stream()
                .map(row -> new AdminAnalyticsVO.ConversionRow(
                        row.teaId(), row.teaName(), row.category(),
                        row.recommendUsers(), row.convertedUsers(),
                        rate(row.convertedUsers(), row.recommendUsers())))
                .toList();
        return new AdminPageVO<>(page, base.page(), base.pageSize(), visible.size());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AdminAnalyticsVO.Trend trend(AnalyticsQuery query) {
        Base base = normalize(query);
        Filter filter = filter(base);

        Map<LocalDate, RecTrendRow> recByDate = mapper.selectRecommendTrend(filter).stream()
                .collect(Collectors.toMap(RecTrendRow::date, row -> row));
        Map<LocalDate, FavTrendRow> favByDate = mapper.selectFavoriteTrend(filter).stream()
                .collect(Collectors.toMap(FavTrendRow::date, row -> row));

        boolean hideRecommend = recByDate.values().stream().anyMatch(row -> !visible(row.recommendUsers()));
        boolean hideFavorite = favByDate.values().stream().anyMatch(row -> !visible(row.favoriteUsers()));
        boolean hideCancel = favByDate.values().stream().anyMatch(row -> !visible(row.cancelUsers()));
        boolean hideConversion = recByDate.values().stream()
                .anyMatch(row -> !conversionVisible(row.recommendUsers(), row.convertedUsers()));
        List<AdminAnalyticsVO.Trend.Point> points = new ArrayList<>();
        for (LocalDate date = base.startDate(); !date.isAfter(base.endDate()); date = date.plusDays(1)) {
            RecTrendRow rec = recByDate.get(date);
            FavTrendRow fav = favByDate.get(date);

            long recommendUsers = rec == null ? 0 : rec.recommendUsers();
            long recommendCount = rec == null ? 0 : rec.recommendCount();
            long favoriteUsers = fav == null ? 0 : fav.favoriteUsers();
            long validFavoriteCount = fav == null ? 0 : fav.validFavoriteCount();
            long cancelFavoriteCount = fav == null ? 0 : fav.cancelFavoriteCount();

            boolean insufficient = hideRecommend || hideConversion;
            long convertedValue = insufficient || rec == null ? 0 : rec.convertedUsers();
            Long convertedUsers = insufficient ? null : convertedValue;
            BigDecimal conversionRate = insufficient ? null : rate(convertedValue, recommendUsers);
            points.add(new AdminAnalyticsVO.Trend.Point(
                    date, hideRecommend ? null : recommendUsers, hideRecommend ? null : recommendCount,
                    hideFavorite ? null : favoriteUsers, hideFavorite ? null : validFavoriteCount,
                    hideCancel ? null : cancelFavoriteCount,
                    convertedUsers, conversionRate, insufficient));
        }

        return new AdminAnalyticsVO.Trend(
                base.startDate(), base.endDate(), base.provinceCode(), base.cityCode(),
                points, observationPending(base.endDate()));
    }

    private Base normalize(AnalyticsQuery query) {
        if (query == null) {
            throw new BizException(400, "查询参数不能为空");
        }

        LocalDate start = query.startDate();
        LocalDate end = query.endDate();
        if ((start == null) != (end == null)) {
            throw new BizException(400, "开始日期和结束日期必须同时填写");
        }
        if (start == null) {
            LocalDate today = LocalDate.now(dashboardClock.withZone(BUSINESS_ZONE));
            end = today;
            start = today.minusDays(6);
        }
        validateDate(start);
        validateDate(end);
        if (start.isAfter(end)) {
            throw new BizException(400, "开始日期不能晚于结束日期");
        }
        if (ChronoUnit.DAYS.between(start, end) >= MAX_RANGE_DAYS) {
            throw new BizException(400, "自定义查询范围不能超过90天");
        }

        String province = normalizeCode(query.provinceCode());
        String city = normalizeCode(query.cityCode());
        validateRegion(province, city);

        long page = query.page() == null ? 1 : query.page();
        long pageSize = query.pageSize() == null ? 10 : query.pageSize();
        if (page < 1) {
            throw new BizException(400, "页码必须大于或等于1");
        }
        if (pageSize < 1 || pageSize > 100) {
            throw new BizException(400, "每页数量必须在1到100之间");
        }
        long offset;
        try {
            offset = Math.multiplyExact(page - 1, pageSize);
        } catch (ArithmeticException overflow) {
            throw new BizException(400, "查询页码过大");
        }

        boolean unboundedEnd = end.equals(MAX_DATE);
        return new Base(
                start, end,
                unboundedEnd ? null : end.plusDays(1),
                start.atStartOfDay(),
                unboundedEnd ? null : end.plusDays(1).atStartOfDay(),
                province, city, page, pageSize, offset
        );
    }

    private void validateRegion(String province, String city) {
        boolean provinceUnknown = RegionSnapshot.UNKNOWN_CODE.equals(province);
        boolean cityUnknown = RegionSnapshot.UNKNOWN_CODE.equals(city);

        if (province != null && !provinceUnknown && !regionResolver.isKnownProvinceCode(province)) {
            throw new BizException(400, "省份编码不正确");
        }

        String cityProvince = null;
        if (city != null && !cityUnknown) {
            cityProvince = regionResolver.provinceCodeOfCity(city);
            if (cityProvince == null) {
                throw new BizException(400, "城市编码不正确");
            }
        }

        if (province != null && city != null) {
            if (provinceUnknown || cityUnknown) {
                if (!(provinceUnknown && cityUnknown)) {
                    throw new BizException(400, "省份与城市不匹配");
                }
            } else if (!province.equals(cityProvince)) {
                throw new BizException(400, "城市不属于所选省份");
            }
        }
    }

    private static void validateDate(LocalDate date) {
        if (date.isBefore(MIN_DATE) || date.isAfter(MAX_DATE)) {
            throw new BizException(400, "查询日期超出允许范围");
        }
    }

    private static String normalizeLevel(String value) {
        String level = trim(value);
        if (level == null) {
            return "city";
        }
        level = level.toLowerCase(Locale.ROOT);
        if (!"city".equals(level) && !"province".equals(level)) {
            throw new BizException(400, "地区层级不正确");
        }
        return level;
    }

    private static String normalizeSort(String value, Set<String> allowed, String defaultSort) {
        String sort = trim(value);
        if (sort == null) {
            return defaultSort;
        }
        for (String field : allowed) {
            if (field.equalsIgnoreCase(sort)) {
                return field;
            }
        }
        throw new BizException(400, "排序字段不正确");
    }

    private static boolean isDescending(String value) {
        String order = trim(value);
        if (order == null || "desc".equalsIgnoreCase(order)) {
            return true;
        }
        if ("asc".equalsIgnoreCase(order)) {
            return false;
        }
        throw new BizException(400, "排序方向不正确");
    }

    private static String normalizeCode(String value) {
        String code = trim(value);
        return code == null ? null : code.toUpperCase(Locale.ROOT);
    }

    private static String trim(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static Filter filter(Base base) {
        return new Filter(
                base.startDate(), base.endExclusiveDate(),
                base.startAt(), base.endExclusiveAt(),
                base.provinceCode(), base.cityCode()
        );
    }

    private Long visibleRegionValue(RegionRow row, String sortBy) {
        if ("favoriteUsers".equals(sortBy)) {
            return visibleValue(row.favoriteUsers());
        }
        return visibleValue(row.recommendUsers());
    }

    private Long visibleTeaValue(TeaRow row, String sortBy) {
        if ("favoriteUsers".equals(sortBy)) {
            return visibleValue(row.favoriteUsers());
        }
        return visibleValue(row.recommendUsers());
    }

    private Long visibleCategoryValue(CategoryRow row, String sortBy) {
        if ("favoriteUsers".equals(sortBy)) {
            return visibleValue(row.favoriteUsers());
        }
        return visibleValue(row.recommendUsers());
    }

    private AdminAnalyticsVO.RegionRow toRegionRow(RegionRow row, boolean hideRecommend, boolean hideFavorite, boolean hideCancel) {
        boolean recommendVisible = !hideRecommend && visible(row.recommendUsers());
        boolean favoriteVisible = !hideFavorite && visible(row.favoriteUsers());
        boolean knownRegion = !RegionSnapshot.UNKNOWN_CODE.equals(row.provinceCode())
                && !RegionSnapshot.UNKNOWN_CODE.equals(row.cityCode());
        String topRecommendTea = knownRegion && recommendVisible
                && row.topRecommendTeaUsers() != null
                && row.topRecommendTeaUsers() >= minSampleUsers
                ? row.topRecommendTeaName() : null;
        String topFavoriteTea = knownRegion && favoriteVisible
                && row.topFavoriteTeaUsers() != null
                && row.topFavoriteTeaUsers() >= minSampleUsers
                ? row.topFavoriteTeaName() : null;

        return new AdminAnalyticsVO.RegionRow(
                row.provinceCode(), row.provinceName(), row.cityCode(), row.cityName(),
                recommendVisible ? row.recommendUsers() : null,
                recommendVisible ? row.recommendCount() : null,
                favoriteVisible ? row.favoriteUsers() : null,
                favoriteVisible ? row.validFavoriteCount() : null,
                !hideCancel && visible(row.cancelUsers()) ? row.cancelFavoriteCount() : null,
                topRecommendTea, topFavoriteTea,
                !recommendVisible, !favoriteVisible
        );
    }

    private AdminAnalyticsVO.TeaRow toTeaRow(TeaRow row, boolean hideRecommend, boolean hideFavorite) {
        boolean recommendVisible = !hideRecommend && visible(row.recommendUsers());
        boolean favoriteVisible = !hideFavorite && visible(row.favoriteUsers());
        return new AdminAnalyticsVO.TeaRow(
                row.teaId(), row.teaName(), row.category(),
                recommendVisible ? row.recommendUsers() : null,
                recommendVisible ? row.recommendCount() : null,
                favoriteVisible ? row.favoriteUsers() : null,
                favoriteVisible ? row.validFavoriteCount() : null,
                !recommendVisible, !favoriteVisible
        );
    }

    private AdminAnalyticsVO.CategoryRow toCategoryRow(CategoryRow row, boolean hideRecommend, boolean hideFavorite) {
        boolean recommendVisible = !hideRecommend && visible(row.recommendUsers());
        boolean favoriteVisible = !hideFavorite && visible(row.favoriteUsers());
        return new AdminAnalyticsVO.CategoryRow(
                row.category(),
                recommendVisible ? row.recommendUsers() : null,
                recommendVisible ? row.recommendCount() : null,
                favoriteVisible ? row.favoriteUsers() : null,
                favoriteVisible ? row.validFavoriteCount() : null,
                !recommendVisible, !favoriteVisible
        );
    }

    private static <T, V extends Comparable<V>> Comparator<T> nullsLast(
            Function<T, V> value, boolean desc, Comparator<T> tie) {
        Comparator<T> primary = (left, right) -> {
            V a = value.apply(left);
            V b = value.apply(right);
            if (a == null && b == null) {
                return 0;
            }
            if (a == null) {
                return 1;
            }
            if (b == null) {
                return -1;
            }
            int result = a.compareTo(b);
            return desc ? -result : result;
        };
        return primary.thenComparing(tie);
    }

    private static <T> List<T> page(List<T> rows, Base base) {
        if (base.offset() >= rows.size()) {
            return List.of();
        }
        int from = (int) base.offset();
        int to = (int) Math.min((long) rows.size(), base.offset() + base.pageSize());
        return rows.subList(from, to);
    }

    private static BigDecimal rate(long convertedUsers, long recommendUsers) {
        if (recommendUsers <= 0) {
            return null;
        }
        return BigDecimal.valueOf(convertedUsers)
                .multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(recommendUsers), 2, RoundingMode.HALF_UP);
    }

    private boolean conversionVisible(long recommended, long converted) {
        return visible(recommended) && visible(converted) && visible(recommended - converted);
    }

    private boolean visible(long users) {
        return users == 0 || users >= minSampleUsers;
    }

    private Long visibleValue(long users) {
        return visible(users) ? users : null;
    }

    private boolean observationPending(LocalDate endDate) {
        return dashboardClock.instant().isBefore(
                endDate.plusDays(2).atStartOfDay(BUSINESS_ZONE).toInstant());
    }
}
