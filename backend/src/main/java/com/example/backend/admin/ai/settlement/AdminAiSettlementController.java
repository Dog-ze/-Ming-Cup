package com.example.backend.admin.ai.settlement;

import com.example.backend.admin.ai.settlement.vo.AdminAiSettlementVO;
import com.example.backend.admin.user.vo.AdminPageVO;
import com.example.backend.common.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 现有 AI 问答管理下的“异常积分核对”，复用管理端登录鉴权。 */
@RestController
@RequestMapping("/api/admin/ai/settlements")
@RequiredArgsConstructor
public class AdminAiSettlementController {
    private final AdminAiSettlementService settlementService;

    @GetMapping
    public Result<AdminPageVO<AdminAiSettlementVO>> page(@ModelAttribute AdminAiSettlementQuery query) {
        return Result.ok(settlementService.page(query));
    }

    @GetMapping("/{id}")
    public Result<AdminAiSettlementVO> detail(@PathVariable("id") Long id) {
        return Result.ok(settlementService.detail(id));
    }

    @ExceptionHandler({BindException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class})
    public Result<Void> handleInvalidQuery() {
        return Result.fail(400, "查询参数格式不正确");
    }
}
