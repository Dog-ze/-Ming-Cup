package com.example.backend.admin.ai;

import com.example.backend.admin.ai.mapper.AdminAiQueryMapper;
import com.example.backend.admin.ai.vo.AdminAiLogVO;
import com.example.backend.admin.ai.vo.AdminAiOverviewVO;
import com.example.backend.admin.ai.vo.AdminAiTrendVO;
import com.example.backend.admin.ai.vo.AdminAiErrorVO;
import com.example.backend.admin.ai.vo.AdminAiErrorSummaryVO;
import com.example.backend.admin.user.vo.AdminPageVO;
import com.example.backend.ai.TeaQuestionClassifier;
import com.example.backend.common.BizException;
import com.example.backend.enums.AiQuestionStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminAiService {
    private static final LocalDate MIN_DATE = LocalDate.of(1000, 1, 1);
    private static final LocalDate MAX_DATE = LocalDate.of(9999, 12, 31);
    private final AdminAiQueryMapper queryMapper;
    private final Clock dashboardClock;
    private static final Set<String> ERROR_STAGES = Set.of("VALIDATE", "RATE_LIMIT", "POINTS", "CLASSIFY",
            "CONTEXT", "ANSWER", "DELIVERY", "REFUND");

    private record Paging(long page, long size, long offset) {}
    private record Criteria(Long userId, String requestId, LocalDateTime start, LocalDateTime end) {}

    private record OverviewRange(LocalDate start, LocalDate end) {}

    /** 多次聚合读取同一份 InnoDB 快照，避免趋势合计与卡片不一致。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AdminAiOverviewVO overview(AdminAiOverviewQuery query) {
        var range = overviewRange(query);
        var bounds = criteria(null, null, range.start(), range.end());
        var filter = new AdminAiQueryMapper.OverviewFilter(bounds.start(), bounds.end());
        var stats = queryMapper.selectOverviewStatistics(filter);
        long finished = stats.totalCount() - stats.processingCount();
        BigDecimal successRate = finished == 0 ? null : BigDecimal.valueOf(stats.normalCount())
                .movePointRight(2).divide(BigDecimal.valueOf(finished), 2, RoundingMode.HALF_UP);
        BigDecimal average = stats.averageDurationMs() == null ? null
                : stats.averageDurationMs().setScale(2, RoundingMode.HALF_UP);

        var daily = new HashMap<LocalDate, AdminAiTrendVO>();
        for (var row : queryMapper.selectOverviewTrend(filter)) {
            daily.put(row.date(), row);
        }
        var trend = range.start().datesUntil(range.end().plusDays(1))
                .map(date -> daily.getOrDefault(date, new AdminAiTrendVO(date, 0, 0)))
                .toList();
        return new AdminAiOverviewVO(range.start(), range.end(), stats.totalCount(), finished,
                stats.normalCount(), stats.failureCount(), stats.processingCount(), successRate, average,
                stats.retryTotal(), trend, queryMapper.selectIntentDistribution(filter),
                queryMapper.selectTeaRanking(filter), queryMapper.selectMissingTeaRanking(filter));
    }

    private OverviewRange overviewRange(AdminAiOverviewQuery query) {
        if (query == null) throw new BizException(400, "查询参数不能为空");
        LocalDate start = query.startDate();
        LocalDate end = query.endDate();
        if (start != null || end != null) {
            if (query.days() != null) throw new BizException(400, "快捷日期和自定义日期不能同时使用");
            if (start == null || end == null) throw new BizException(400, "开始日期和结束日期必须同时填写");
            // 首尾两天都计入查询范围。日期顺序和数据库支持范围由 criteria 统一校验。
            if (ChronoUnit.DAYS.between(start, end) >= 90) {
                throw new BizException(400, "自定义查询范围不能超过90天");
            }
            return new OverviewRange(start, end);
        }
        int days = query.days() == null ? 7 : query.days();
        if (days != 1 && days != 7 && days != 30) throw new BizException(400, "查询天数仅支持1天、7天或30天");
        LocalDate today = LocalDate.now(dashboardClock);
        return new OverviewRange(today.minusDays(days - 1L), today);
    }

    public AdminPageVO<AdminAiLogVO> page(AdminAiLogQuery query) {
        if (query == null) throw new BizException(400, "查询参数不能为空");
        var p = paging(query.page(), query.pageSize());
        var filter = buildFilter(query);
        long total = queryMapper.count(filter);
        List<AdminAiLogVO> list = p.offset() >= total ? List.of() : queryMapper.selectPage(filter, p.offset(), p.size());
        return new AdminPageVO<>(list, p.page(), p.size(), total);
    }

    public AdminPageVO<AdminAiErrorVO> errorPage(AdminAiErrorQuery query) {
        if (query == null) throw new BizException(400, "查询参数不能为空");
        var p = paging(query.page(), query.pageSize());
        var filter = buildErrorFilter(query);
        long total = queryMapper.countErrors(filter);
        List<AdminAiErrorVO> rows = p.offset() >= total ? List.of()
                : queryMapper.selectErrorPage(filter, p.offset(), p.size());
        return new AdminPageVO<>(rows, p.page(), p.size(), total);
    }

    public AdminAiErrorSummaryVO errorSummary(AdminAiErrorQuery query) {
        if (query == null) throw new BizException(400, "查询参数不能为空");
        return queryMapper.selectErrorSummary(buildErrorFilter(query));
    }

    private AdminAiQueryMapper.ErrorFilter buildErrorFilter(AdminAiErrorQuery query) {
        var common = criteria(query.userId(), query.requestId(), query.startDate(), query.endDate());
        String type = enumName(query.errorType(), AdminAiErrorType.class, "异常类别");
        boolean failedOnly = Boolean.TRUE.equals(query.failedOnly());
        if (failedOnly && AdminAiErrorType.TIMEOUT_PENDING.name().equals(type)) {
            throw new BizException(400, "已失败记录不能同时筛选超时待核对");
        }
        String stage = trim(query.errorStage());
        if (stage != null) {
            stage = stage.toUpperCase(Locale.ROOT);
            if (!ERROR_STAGES.contains(stage)) throw new BizException(400, "异常阶段不正确");
        }
        String code = trim(query.errorCode());
        if (code != null) {
            if (!code.matches("[A-Za-z0-9_-]{1,64}")) throw new BizException(400, "异常编码格式不正确");
            code = code.toUpperCase(Locale.ROOT);
        }
        // 与 V5 的 DATETIME(3) 对齐，分页和计数共用同一个截止时刻。
        var cutoff = LocalDateTime.now(dashboardClock).truncatedTo(ChronoUnit.MILLIS).minusSeconds(120);
        return new AdminAiQueryMapper.ErrorFilter(common.userId(), common.requestId(), type, stage, code,
                common.start(), common.end(), cutoff, failedOnly);
    }

    private static Paging paging(Long pageNumber, Long pageSize) {
        long page = pageNumber == null ? 1 : pageNumber;
        long size = pageSize == null ? 10 : pageSize;
        if (page < 1) throw new BizException(400, "页码必须大于或等于1");
        if (size < 1 || size > 100) throw new BizException(400, "每页数量必须在1到100之间");
        long offset;
        try {
            offset = Math.multiplyExact(page - 1, size);
        } catch (ArithmeticException overflow) {
            throw new BizException(400, "查询页码过大");
        }

        return new Paging(page, size, offset);
    }

    public AdminAiLogVO detail(Long id) {
        if (id == null || id <= 0) throw new BizException(400, "问答记录ID必须大于0");
        var row = queryMapper.selectDetail(id);
        if (row == null) throw new BizException(404, "问答记录不存在");
        return row;
    }

    private AdminAiQueryMapper.Filter buildFilter(AdminAiLogQuery query) {
        var common = criteria(query.userId(), query.requestId(), query.startDate(), query.endDate());
        String tea = trim(query.teaName());
        if (tea != null && tea.codePointCount(0, tea.length()) > 100) {
            throw new BizException(400, "茶叶名称不能超过100个字符");
        }
        String status = enumName(query.status(), AiQuestionStatus.class, "处理状态");
        String group = enumName(query.statusGroup(), AdminAiStatusGroup.class, "组合处理状态");
        if (status != null && group != null) {
            throw new BizException(400, "处理状态与组合处理状态不能同时使用");
        }
        boolean exact = Boolean.TRUE.equals(query.exactTeaName());
        if (exact && tea == null) throw new BizException(400, "精确查询时必须填写茶叶名称");
        return new AdminAiQueryMapper.Filter(common.userId(), common.requestId(), tea,
                enumName(query.scope(), TeaQuestionClassifier.Scope.class, "问题相关性"),
                enumName(query.intent(), TeaQuestionClassifier.Intent.class, "问题类型"),
                status, common.start(), common.end(), group, exact, Boolean.TRUE.equals(query.hasDuration()));
    }

    private static Criteria criteria(Long userId, String rawRequestId, LocalDate start, LocalDate end) {
        if (userId != null && userId <= 0) throw new BizException(400, "用户ID必须大于0");
        String requestId = trim(rawRequestId);
        if (requestId != null && !requestId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BizException(400, "请求ID格式不正确");
        }
        validateDate(start);
        validateDate(end);
        if (start != null && end != null && start.isAfter(end)) {
            throw new BizException(400, "开始日期不能晚于结束日期");
        }
        // V5 的 DATETIME 存储上海本地时间。末日包含全天，不对索引列做日期转换。
        return new Criteria(userId, requestId,
                start == null ? null : start.atStartOfDay(),
                end == null || end.equals(MAX_DATE) ? null : end.plusDays(1).atStartOfDay());
    }

    private static void validateDate(LocalDate date) {
        if (date != null && (date.isBefore(MIN_DATE) || date.isAfter(MAX_DATE))) {
            throw new BizException(400, "查询日期超出允许范围");
        }
    }

    private static String trim(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static <E extends Enum<E>> String enumName(String value, Class<E> type, String field) {
        String input = trim(value);
        if (input == null) return null;
        try {
            return Enum.valueOf(type, input.toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException invalid) {
            throw new BizException(400, field + "不正确");
        }
    }
}
