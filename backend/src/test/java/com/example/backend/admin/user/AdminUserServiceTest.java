package com.example.backend.admin.user;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import com.example.backend.admin.operationlog.AdminOperationLogService;
import com.example.backend.common.BizException;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import com.example.backend.entity.User;
import com.example.backend.mapper.QuestionnaireMapper;
import com.example.backend.mapper.TeaRecordMapper;
import com.example.backend.mapper.UserMapper;
import com.example.backend.mapper.UserPointAccountMapper;
import com.example.backend.point.PointService;
import com.example.backend.point.vo.PointTransactionPageVO;
import com.example.backend.point.vo.PointTransactionVO;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AdminUserServiceTest {

    @BeforeAll
    static void initializeUserMetadata() {
        if (TableInfoHelper.getTableInfo(User.class) == null) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "m04"), User.class);
        }
    }


    private final UserMapper users = mock(UserMapper.class);
    private final AdminOperationLogService logs = mock(AdminOperationLogService.class);
    private final AdminUserService service = new AdminUserService(users, mock(QuestionnaireMapper.class),
            mock(TeaRecordMapper.class), logs, mock(UserPointAccountMapper.class), mock(PointService.class));

    private User user(int status, String city) {
        User u = new User();
        u.setId(8L);
        u.setStatus(status);
        u.setCity(city);
        return u;
    }

    private void expectFailure(Integer target, int code) {
        assertThatThrownBy(() -> service.updateStatus(8L, target))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(code));
        verifyNoInteractions(logs);
    }

    @ParameterizedTest
    @CsvSource({"1,0,disable", "0,1,enable"})
    void recordsOnlyRealChangesAndReturnsFreshData(int before, int target, String action) {
        User original = user(before, "广州");
        when(users.selectById(8L)).thenReturn(original);
        when(users.update(isNull(), any())).thenReturn(1);
        when(users.selectOne(any())).thenReturn(user(target, "深圳"));
        var result = service.updateStatus(8L, target);
        assertThat(result.status()).isEqualTo(target);
        assertThat(result.city()).isEqualTo("深圳");
        assertThat(original.getStatus()).isEqualTo(before);
        verify(logs).recordCurrentAdmin("user", action, 8L, Map.of("beforeStatus", before, "afterStatus", target));
        verifyNoMoreInteractions(logs);
    }

    @Test
    void repeatedDisableDoesNotIssueUpdateOrLog() {
        when(users.selectById(8L)).thenReturn(user(0, "广州"));
        when(users.selectOne(any())).thenReturn(user(0, "深圳"));
        assertThat(service.updateStatus(8L, 0).city()).isEqualTo("深圳");
        verify(users, never()).update(any(), any());
        verifyNoInteractions(logs);
    }

    @Test
    void anotherAdminAlreadyDisabledTheAccount() {
        when(users.selectById(8L)).thenReturn(user(1, "广州"));
        when(users.update(isNull(), any())).thenReturn(0);
        when(users.selectOne(any())).thenReturn(user(0, "深圳"));
        assertThat(service.updateStatus(8L, 0).status()).isZero();
        verifyNoInteractions(logs);
    }

    @Test
    void conflictingStatusRequiresRefresh() {
        when(users.selectById(8L)).thenReturn(user(1, "广州"));
        when(users.update(isNull(), any())).thenReturn(0);
        when(users.selectOne(any())).thenReturn(user(1, "深圳"));
        expectFailure(0, 409);
    }

    @Test
    void deletedAfterInitialReadReturnsNotFound() {
        when(users.selectById(8L)).thenReturn(user(1, "广州"));
        when(users.update(isNull(), any())).thenReturn(0);
        when(users.selectOne(any())).thenReturn(null);
        expectFailure(0, 404);
    }

    @Test
    void missingUserReturnsNotFound() {
        expectFailure(0, 404);
        verify(users, never()).update(any(), any());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {-1, 2, 42})
    void invalidStatusNeverTouchesDatabase(Integer target) {
        expectFailure(target, 400);
        verifyNoInteractions(users);
    }

    @Test
    void unexpectedUpdateCountIsAnError() {
        when(users.selectById(8L)).thenReturn(user(1, "广州"));
        when(users.update(isNull(), any())).thenReturn(2);
        expectFailure(0, 500);
    }

    @Test
    void pointConsumptionsReturnsOnlyTheSpecifiedUsersDebitRecords() {
        UserMapper userMapper = mock(UserMapper.class);
        PointService pointService = mock(PointService.class);
        User user = new User();
        user.setId(8L);
        when(userMapper.selectById(8L)).thenReturn(user);
        PointTransactionPageVO page = new PointTransactionPageVO(List.of(new PointTransactionVO(
                12L, "AI_CHAT_DEBIT", -10, 30, "SUCCESS", "AI 问茶扣除积分",
                LocalDateTime.of(2026, 10, 27, 10, 0)
        )), 1, 10, 1);
        when(pointService.consumptions(8L, 1, 10)).thenReturn(page);
        AdminUserService service = new AdminUserService(userMapper, mock(QuestionnaireMapper.class),
                mock(TeaRecordMapper.class), mock(AdminOperationLogService.class),
                mock(UserPointAccountMapper.class), pointService);

        PointTransactionPageVO result = service.pointConsumptions(8L, 1, 10);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.records()).singleElement().satisfies(item -> {
            assertThat(item.changeAmount()).isEqualTo(-10);
            assertThat(item.description()).isEqualTo("AI 问茶扣除积分");
        });
        verify(pointService).consumptions(8L, 1, 10);
    }
}
