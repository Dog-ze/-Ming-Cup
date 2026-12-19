package com.example.backend.favorite;

import com.example.backend.common.BizException;
import com.example.backend.analytics.model.FavoriteAction;
import com.example.backend.analytics.service.FavoriteLogService;
import com.example.backend.analytics.service.FavoriteLogService.Context;
import com.example.backend.favorite.dto.FavoriteOperationRequest;
import com.example.backend.mapper.AnalyticsPreferenceMapper;
import com.example.backend.favorite.vo.TeaFavoritePageVO;
import com.example.backend.favorite.vo.TeaFavoriteVO;
import com.example.backend.mapper.TeaFavoriteMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

@Service
@RequiredArgsConstructor
public class TeaFavoriteService {
    private final TeaFavoriteMapper mapper;
    private final ObjectMapper objectMapper;

    private final AnalyticsPreferenceMapper preferenceMapper;
    private final FavoriteLogService favoriteLogService;

    public Context prepareContext(Long userId, Long teaId, FavoriteOperationRequest request) {
        validateTeaId(teaId);
        return favoriteLogService.prepare(userId, request);
    }

    @Transactional
    public boolean addFavorite(Long userId, Long teaId) {
        return addFavorite(userId, teaId, Context.unknown());
    }

    @Transactional
    public boolean addFavorite(Long userId, Long teaId, Context context) {
        validateTeaId(teaId);
        boolean collect = lockPreference(userId);
        var tea = mapper.findTeaSnapshotForShare(teaId);
        if (tea == null || !Integer.valueOf(1).equals(tea.getEnabled())) {
            throw new BizException(404, "该茶叶不存在或已下架");
        }
        mapper.ensureFavoriteRow(userId, teaId);
        if (mapper.activateFavorite(userId, teaId) == 1 && collect) {
            favoriteLogService.append(userId, teaId, FavoriteAction.ADD, tea, context);
        }
        return true;
    }

    @Transactional
    public boolean removeFavorite(Long userId, Long teaId) {
        return removeFavorite(userId, teaId, Context.unknown());
    }

    @Transactional
    public boolean removeFavorite(Long userId, Long teaId, Context context) {
        validateTeaId(teaId);
        boolean collect = lockPreference(userId);
        var tea = collect ? mapper.findTeaSnapshotForShare(teaId) : null;
        if (mapper.removeFavorite(userId, teaId) == 1 && collect) {
            favoriteLogService.append(userId, teaId, FavoriteAction.REMOVE, tea, context);
        }
        return false;
    }

    private boolean lockPreference(Long userId) {
        Integer enabled = preferenceMapper.lockEnabled(userId);
        if (enabled == null) throw new BizException(40101, "登录已失效，请重新登录");
        return enabled == 1;
    }

    public List<Long> getFavoriteStatus(Long userId, List<Long> teaIds) {
        if (teaIds == null || teaIds.isEmpty()) return List.of();
        if (teaIds.size() > 50) throw new BizException(400, "一次最多查询50款茶叶");
        teaIds.forEach(this::validateTeaId);
        return mapper.findFavoriteTeaIds(userId, teaIds.stream().distinct().toList());
    }

    @Transactional(readOnly = true)
    public TeaFavoritePageVO getFavorites(Long userId, int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 50) throw new BizException(400, "分页参数不正确");
        long offset = (page - 1L) * pageSize;
        long total = mapper.countFavorites(userId);
        if (offset >= total) return new TeaFavoritePageVO(List.of(), total, page, pageSize, false);
        var records = mapper.findFavorites(userId, offset, pageSize).stream().map(this::toVO).toList();
        return new TeaFavoritePageVO(records, total, page, pageSize, offset + records.size() < total);
    }

    private TeaFavoriteVO toVO(TeaFavoriteMapper.FavoriteRow row) {
        Integer temp = row.getBrewTemp();
        Integer time = row.getBrewTime();
        return new TeaFavoriteVO(row.getTeaId(), row.getName(), row.getCategory(), row.getImageUrl(),
                flavors(row.getFlavorTags()), row.getCaffeine(),
                temp != null && temp > 0 && temp <= 100 ? temp : null,
                time != null && time > 0 && time <= 86400 ? time : null, row.getFavoritedAt());
    }

    private List<String> flavors(String json) {
        if (!StringUtils.hasText(json)) return List.of();
        try {
            List<String> tags = objectMapper.readValue(json, new TypeReference<List<String>>() {});
            return tags == null ? List.of() : tags.stream().filter(StringUtils::hasText)
                    .map(String::strip).distinct().limit(10).toList();
        } catch (JacksonException invalidTags) {
            return List.of();
        }
    }

    private void validateTeaId(Long id) {
        if (id == null || id <= 0) throw new BizException(400, "茶叶编号不正确");
    }
}
