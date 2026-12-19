package com.example.backend.analytics.controller;

import com.example.backend.common.BizException;
import com.example.backend.common.Result;
import com.example.backend.mapper.AnalyticsPreferenceMapper;
import com.example.backend.security.CurrentUser;
import lombok.AllArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/user/analytics-preference")
@AllArgsConstructor
public class AnalyticsPreferenceController {
    private final AnalyticsPreferenceMapper preferenceMapper;

    @GetMapping
    public ResponseEntity<Result<PreferenceResponse>> getPreference() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Result.ok(new PreferenceResponse(preferenceMapper.isEnabled(CurrentUser.id()))));
    }

    @PutMapping
    public Result<PreferenceResponse> updatePreference(@RequestBody PreferenceRequest request) {
        if (request == null || request.enabled() == null) {
            throw new BizException(400, "请选择是否开启统计采集");
        }
        preferenceMapper.setEnabled(CurrentUser.id(), request.enabled());
        return Result.ok(new PreferenceResponse(request.enabled()));
    }

    public record PreferenceRequest(Boolean enabled) {}
    public record PreferenceResponse(boolean enabled) {}
}
