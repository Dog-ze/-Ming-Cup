package com.example.backend.favorite;

import com.example.backend.common.Result;
import com.example.backend.common.BizException;
import com.example.backend.favorite.dto.FavoriteOperationRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import com.example.backend.favorite.dto.FavoriteStatusRequest;
import com.example.backend.favorite.vo.TeaFavoritePageVO;
import com.example.backend.security.CurrentUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/favorites")
@RequiredArgsConstructor
public class TeaFavoriteController {
    private final TeaFavoriteService service;

    @PutMapping("/{teaId}")
    public Result<Boolean> addFavorite(@PathVariable Long teaId,
                                       @RequestBody(required = false) FavoriteOperationRequest request) {
        return change(teaId, request, true);
    }

    @DeleteMapping("/{teaId}")
    public Result<Boolean> removeFavorite(@PathVariable Long teaId,
                                          @RequestBody(required = false) FavoriteOperationRequest request) {
        return change(teaId, request, false);
    }

    private Result<Boolean> change(Long teaId, FavoriteOperationRequest request, boolean active) {
        Long userId = CurrentUser.id();
        try {
            var context = service.prepareContext(userId, teaId, request);
            return Result.ok(active ? service.addFavorite(userId, teaId, context)
                    : service.removeFavorite(userId, teaId, context));
        } catch (DataAccessException | TransactionException e) {
            throw new BizException(503, "收藏暂时未能完成，请刷新后重试");
        }
    }

    @PostMapping("/status")
    public Result<List<Long>> getFavoriteStatus(@Valid @RequestBody FavoriteStatusRequest request) {
        return Result.ok(service.getFavoriteStatus(CurrentUser.id(), request.teaIds()));
    }

    @GetMapping
    public Result<TeaFavoritePageVO> getFavorites(@RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(defaultValue = "10") int pageSize) {
        return Result.ok(service.getFavorites(CurrentUser.id(), page, pageSize));
    }
}
