package com.example.backend.admin.ai;

import com.example.backend.admin.ai.vo.AdminAiLogVO;
import com.example.backend.admin.ai.vo.AdminAiOverviewVO;
import com.example.backend.admin.ai.vo.AdminAiErrorVO;
import com.example.backend.admin.ai.vo.AdminAiErrorSummaryVO;
import com.example.backend.admin.user.vo.AdminPageVO;
import com.example.backend.common.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api/admin/ai")
@RequiredArgsConstructor
public class AdminAiController {
    private final AdminAiService adminAiService;

    @GetMapping("/overview")
    public Result<AdminAiOverviewVO> overview(@ModelAttribute AdminAiOverviewQuery query) {
        return Result.ok(adminAiService.overview(query));
    }

    @GetMapping("/logs")
    public Result<AdminPageVO<AdminAiLogVO>> page(@ModelAttribute AdminAiLogQuery query) {
        return Result.ok(adminAiService.page(query));
    }

    @GetMapping("/logs/{id}")
    public Result<AdminAiLogVO> detail(@PathVariable("id") Long id) {
        return Result.ok(adminAiService.detail(id));
    }

    @GetMapping("/errors")
    public Result<AdminPageVO<AdminAiErrorVO>> errors(@ModelAttribute AdminAiErrorQuery query) {
        return Result.ok(adminAiService.errorPage(query));
    }

    @GetMapping("/errors/summary")
    public Result<AdminAiErrorSummaryVO> errorSummary(@ModelAttribute AdminAiErrorQuery query) {
        return Result.ok(adminAiService.errorSummary(query));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, MethodArgumentTypeMismatchException.class})
    public Result<Void> handleInvalidQuery() {
        return Result.fail(400, "查询参数格式不正确");
    }
}
