package com.example.backend.favorite;

import com.example.backend.common.BizException;
import com.example.backend.favorite.dto.FavoriteStatusRequest;
import com.example.backend.mapper.TeaFavoriteMapper;
import com.example.backend.mapper.AnalyticsPreferenceMapper;
import com.example.backend.analytics.service.FavoriteLogService;
import com.example.backend.security.CurrentUser;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.json.JsonMapper;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class TeaFavoriteServiceTest {
    @Test
    void rejectsInvalidRequestsBeforeQuerying() {
        var mapper = mock(TeaFavoriteMapper.class);
        var preference = mock(AnalyticsPreferenceMapper.class);
        when(preference.lockEnabled(1L)).thenReturn(0);
        var service = new TeaFavoriteService(mapper, new JsonMapper(), preference, mock(FavoriteLogService.class));
        assertThatThrownBy(() -> service.getFavorites(1L, 0, 10)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.getFavorites(1L, 1, 51)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.addFavorite(1L, -1L)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.getFavoriteStatus(1L, Collections.nCopies(51, 3L))).isInstanceOf(BizException.class);
        verifyNoInteractions(mapper);
    }

    @Test
    void rejectsDisabledTeaButAllowsRemoval() {
        var mapper = mock(TeaFavoriteMapper.class);
        when(mapper.findTeaSnapshotForShare(2L)).thenReturn(null);
        var preference = mock(AnalyticsPreferenceMapper.class);
        when(preference.lockEnabled(1L)).thenReturn(0);
        var service = new TeaFavoriteService(mapper, new JsonMapper(), preference, mock(FavoriteLogService.class));
        assertThatThrownBy(() -> service.addFavorite(1L, 2L)).isInstanceOf(BizException.class);
        verify(mapper, never()).ensureFavoriteRow(any(), any());
        assertThat(service.removeFavorite(1L, 2L)).isFalse();
        verify(mapper).removeFavorite(1L, 2L);
    }

    @Test
    void missingSessionCannotAccessFavorites() {
        CurrentUser.clear();
        var service = mock(TeaFavoriteService.class);
        var controller = new TeaFavoriteController(service);
        assertThatThrownBy(() -> controller.getFavorites(1, 10)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(service);
    }

    /** 在本地 V7 库执行真实 SQL，测试数据仅存在于当前事务。 */
    @Test
    @EnabledIfSystemProperty(named = "favorite.mysql", matches = "true")
    void mysqlAccountIsolationPaginationAndIdempotency() throws Exception {
        var dataSource = new UnpooledDataSource("com.mysql.cj.jdbc.Driver",
                System.getenv("DB_URL"), System.getenv("DB_USERNAME"), System.getenv("DB_PASSWORD"));
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), dataSource));
        config.addMapper(TeaFavoriteMapper.class);
        config.addMapper(AnalyticsPreferenceMapper.class);
        try (var session = new SqlSessionFactoryBuilder().build(config).openSession(false)) {
            var service = new TeaFavoriteService(session.getMapper(TeaFavoriteMapper.class), new JsonMapper(), session.getMapper(AnalyticsPreferenceMapper.class), mock(FavoriteLogService.class));
            var controller = new TeaFavoriteController(service);
            try (var statement = session.getConnection().createStatement()) {
                statement.executeUpdate("INSERT INTO user(id,username,password_hash) VALUES (-701,'favorite-test-701','unused'),(-702,'favorite-test-702','unused')");
                long first, second;
                try (var rows = statement.executeQuery("SELECT id FROM tea WHERE enabled=1 ORDER BY id LIMIT 2")) {
                    assertThat(rows.next()).isTrue();
                    first = rows.getLong(1);
                    assertThat(rows.next()).isTrue();
                    second = rows.getLong(1);
                }
                CurrentUser.set(-701L);
                assertThat(controller.addFavorite(first, null).getData()).isTrue();
                var original = controller.getFavorites(1, 1).getData().records().get(0);
                assertThat(original.name()).isNotBlank();
                assertThat(original.favoritedAt()).isNotNull();
                controller.addFavorite(first, null);
                assertThat(controller.getFavorites(1, 1).getData().records()).containsExactly(original);
                controller.addFavorite(second, null);
                var page = controller.getFavorites(1, 1).getData();
                assertThat(page.total()).isEqualTo(2);
                assertThat(page.hasMore()).isTrue();
                assertThat(page.records().get(0).teaId()).isEqualTo(second);
                assertThat(controller.getFavorites(2, 1).getData().records().get(0).teaId()).isEqualTo(first);
                var request = new FavoriteStatusRequest(List.of(first, second, first));
                CurrentUser.set(-702L);
                assertThat(controller.getFavoriteStatus(request).getData()).isEmpty();
                controller.removeFavorite(first, null);
                CurrentUser.set(-701L);
                assertThat(controller.getFavoriteStatus(request).getData()).containsExactlyInAnyOrder(first, second);
                controller.removeFavorite(first, null);
                assertThat(controller.removeFavorite(first, null).getData()).isFalse();
                assertThat(controller.getFavoriteStatus(request).getData()).containsExactly(second);
                controller.addFavorite(first, null);
                assertThat(controller.getFavorites(1, 10).getData().total()).isEqualTo(2);
                try (var rows = statement.executeQuery("SELECT COUNT(*) FROM user_tea_favorite WHERE user_id=-701")) {
                    rows.next();
                    assertThat(rows.getInt(1)).isEqualTo(2);
                }
            } finally {
                CurrentUser.clear();
                session.rollback(true);
            }
        }
    }
}
