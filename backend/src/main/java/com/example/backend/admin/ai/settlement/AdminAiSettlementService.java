package com.example.backend.admin.ai.settlement;

import com.example.backend.admin.ai.settlement.mapper.AdminAiSettlementMapper;
import com.example.backend.admin.ai.settlement.vo.AdminAiSettlementPointVO;
import com.example.backend.admin.ai.settlement.vo.AdminAiSettlementRow;
import com.example.backend.admin.ai.settlement.vo.AdminAiSettlementVO;
import com.example.backend.admin.user.vo.AdminPageVO;
import com.example.backend.ai.settlement.AiChatSettlementStatus;
import com.example.backend.common.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

/** 管理端“异常积分核对”第一版：仅查询，不提供人工退款、改状态或补流水入口。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminAiSettlementService {
    private static final long MAX_PAGE_SIZE = 100;
    private final AdminAiSettlementMapper mapper;

    public AdminPageVO<AdminAiSettlementVO> page(AdminAiSettlementQuery query) {
        if (query == null) throw new BizException(400, "查询参数不能为空");
        long page = query.page() == null ? 1 : query.page();
        long size = query.pageSize() == null ? 10 : query.pageSize();
        if (page < 1) throw new BizException(400, "页码必须大于或等于1");
        if (size < 1 || size > MAX_PAGE_SIZE) throw new BizException(400, "每页数量必须在1到100之间");
        long offset;
        try {
            offset = Math.multiplyExact(page - 1, size);
        } catch (ArithmeticException overflow) {
            throw new BizException(400, "查询页码过大");
        }

        Long userId = query.userId();
        if (userId != null && userId <= 0) throw new BizException(400, "用户ID必须大于0");
        String requestId = trim(query.requestId());
        if (requestId != null && !requestId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BizException(400, "请求ID格式不正确");
        }
        String status = settlementStatus(query.status());
        var filter = new AdminAiSettlementMapper.Filter(userId, requestId, status,
                Boolean.TRUE.equals(query.onlyAbnormal()));
        long total = mapper.count(filter);
        List<AdminAiSettlementVO> rows = offset >= total ? List.of()
                : mapper.selectPage(filter, offset, size).stream().map(row -> toVO(row, List.of())).toList();
        return new AdminPageVO<>(rows, page, size, total);
    }

    public AdminAiSettlementVO detail(Long id) {
        if (id == null || id <= 0) throw new BizException(400, "结算记录ID必须大于0");
        AdminAiSettlementRow row = mapper.selectDetail(id);
        if (row == null) throw new BizException(404, "AI 问答结算记录不存在");
        String prefix = row.userId() + ":" + row.requestId();
        List<AdminAiSettlementPointVO> transactions = mapper.selectPointRecords(row.userId(), row.id(),
                "ai-chat:" + prefix, "ai-chat-refund:" + prefix);
        return toVO(row, transactions == null ? List.of() : transactions);
    }

    private static AdminAiSettlementVO toVO(AdminAiSettlementRow row, List<AdminAiSettlementPointVO> transactions) {
        return new AdminAiSettlementVO(row.id(), row.userId(), row.requestId(), row.chargedPoints(), row.status(),
                row.retryCount(), row.errorReason(), row.refundErrorReason(), row.deliveryStartedAt(),
                row.refundNextRetryAt(), row.finishedAt(), row.createdAt(), row.updatedAt(), transactions);
    }

    private static String settlementStatus(String raw) {
        String value = trim(raw);
        if (value == null) return null;
        try {
            return AiChatSettlementStatus.valueOf(value.toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException invalid) {
            throw new BizException(400, "结算状态不正确");
        }
    }

    private static String trim(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
