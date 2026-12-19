package com.example.backend.record;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.backend.common.BizException;
import com.example.backend.entity.TeaRecord;
import com.example.backend.entity.UploadFile;
import com.example.backend.mapper.TeaRecordMapper;
import com.example.backend.mapper.UploadFileMapper;
import com.example.backend.mapper.UploadFileReferenceMapper;
import com.example.backend.point.PointService;
import com.example.backend.record.dto.TeaRecordSaveRequest;
import com.example.backend.record.vo.TeaRecordVO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TeaRecordServiceTest {
    private static final String OPERATION_ID = "record_12345678";

    private TeaRecordMapper teaRecordMapper;
    private UploadFileMapper uploadFileMapper;
    private UploadFileReferenceMapper uploadFileReferenceMapper;
    private PointService pointService;
    private PlatformTransactionManager transactionManager;
    private TeaRecordService service;

    @BeforeAll
    static void initializeTeaRecordMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), TeaRecord.class);
    }

    @AfterAll
    static void clearTeaRecordMetadata() {
        TableInfoHelper.remove(TeaRecord.class);
    }

    @BeforeEach
    void setUp() {
        teaRecordMapper = mock(TeaRecordMapper.class);
        uploadFileMapper = mock(UploadFileMapper.class);
        uploadFileReferenceMapper = mock(UploadFileReferenceMapper.class);
        pointService = mock(PointService.class);
        transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenAnswer(invocation -> mock(TransactionStatus.class));
        service = new TeaRecordService(teaRecordMapper, new ObjectMapper(), pointService,
                uploadFileMapper, uploadFileReferenceMapper, transactionManager);
    }

    @Test
    void retryWithSameOperationIdReturnsExistingRecordWithoutInsertOrReward() {
        TeaRecord existing = savedRecord();
        when(teaRecordMapper.selectByUserIdAndOperationId(7L, OPERATION_ID)).thenReturn(existing);

        TeaRecordVO result = service.create(7L, sameContent(OPERATION_ID));

        assertThat(result.id()).isEqualTo(42L);
        assertThat(result.price()).isEqualByComparingTo("12.50");
        assertThat(result.images()).containsExactly("/uploads/records/a.jpg");
        verify(teaRecordMapper, never()).insert(any(TeaRecord.class));
        verifyNoInteractions(pointService);
    }

    @Test
    void sameOperationIdWithDifferentContentIsAConflictNotASilentReplay() {
        when(teaRecordMapper.selectByUserIdAndOperationId(7L, OPERATION_ID)).thenReturn(savedRecord());
        TeaRecordSaveRequest differentTea = new TeaRecordSaveRequest(
                "碧螺春", "绿茶", "狮峰", "线上购买", new BigDecimal("12.5"), 85, 5,
                "豆香明显", List.of("/uploads/records/a.jpg"), OPERATION_ID
        );

        assertThatThrownBy(() -> service.create(7L, differentTea))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getCode()).isEqualTo(409));

        verify(teaRecordMapper, never()).insert(any(TeaRecord.class));
        verifyNoInteractions(pointService);
    }

    @Test
    void firstInsertPersistsOperationIdAndRewardsExactlyOnce() {
        when(teaRecordMapper.insert(any(TeaRecord.class))).thenAnswer(invocation -> {
            TeaRecord inserted = invocation.getArgument(0);
            inserted.setId(100L);
            return 1;
        });

        TeaRecordVO result = service.create(7L, sameContent(OPERATION_ID));

        ArgumentCaptor<TeaRecord> captor = ArgumentCaptor.forClass(TeaRecord.class);
        verify(teaRecordMapper).insert(captor.capture());
        assertThat(captor.getValue().getOperationId()).isEqualTo(OPERATION_ID);
        assertThat(captor.getValue().getUserId()).isEqualTo(7L);
        assertThat(captor.getValue().getImages()).isEqualTo("[\"/uploads/records/a.jpg\"]");
        assertThat(result.id()).isEqualTo(100L);
        verify(pointService, times(1)).rewardDailyTeaRecord(7L, 100L);
        verify(transactionManager, atLeastOnce()).commit(any(TransactionStatus.class));
        verify(transactionManager, never()).rollback(any(TransactionStatus.class));
    }

    @Test
    void legacyClientWithoutOperationIdStillCreatesAndRewards() {
        when(teaRecordMapper.insert(any(TeaRecord.class))).thenAnswer(invocation -> {
            TeaRecord inserted = invocation.getArgument(0);
            inserted.setId(101L);
            return 1;
        });

        TeaRecordVO result = service.create(7L, sameContent(null));

        ArgumentCaptor<TeaRecord> captor = ArgumentCaptor.forClass(TeaRecord.class);
        verify(teaRecordMapper).insert(captor.capture());
        assertThat(captor.getValue().getOperationId()).isNull();
        assertThat(result.id()).isEqualTo(101L);
        verify(pointService, times(1)).rewardDailyTeaRecord(7L, 101L);
    }

    @Test
    void concurrentWinnerConflictIsReplayedFromTheCommittedRecordWithoutReward() {
        // 第一次查找看不到赢家；插入撞唯一键后，第二次查找发生在回滚后的新事务中。
        when(teaRecordMapper.selectByUserIdAndOperationId(7L, OPERATION_ID))
                .thenReturn(null, savedRecord());
        when(teaRecordMapper.insert(any(TeaRecord.class)))
                .thenThrow(new DuplicateKeyException("Duplicate entry for key uk_tea_record_user_operation"));

        TeaRecordVO result = service.create(7L, sameContent(OPERATION_ID));

        assertThat(result.id()).isEqualTo(42L);
        verify(teaRecordMapper, times(1)).insert(any(TeaRecord.class));
        verify(teaRecordMapper, times(2)).selectByUserIdAndOperationId(7L, OPERATION_ID);
        verify(pointService, never()).rewardDailyTeaRecord(anyLong(), anyLong());
        verify(transactionManager, atLeastOnce()).rollback(any(TransactionStatus.class));
    }

    @Test
    void unconvincingUniqueKeyConflictIsRethrownInsteadOfBeingTreatedAsReplay() {
        when(teaRecordMapper.selectByUserIdAndOperationId(7L, OPERATION_ID)).thenReturn(null);
        when(teaRecordMapper.insert(any(TeaRecord.class)))
                .thenThrow(new DuplicateKeyException("Duplicate entry for another unique key"));

        assertThatThrownBy(() -> service.create(7L, sameContent(OPERATION_ID)))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("another unique key");

        verify(teaRecordMapper, times(2)).selectByUserIdAndOperationId(7L, OPERATION_ID);
        verifyNoInteractions(pointService);
    }

    @Test
    void insertFailureIsNotTreatedAsSuccessfulFirstInsert() {
        when(teaRecordMapper.insert(any(TeaRecord.class))).thenReturn(0);

        assertThatThrownBy(() -> service.create(7L, sameContent(OPERATION_ID)))
                .isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(pointService);
        verify(transactionManager, atLeastOnce()).rollback(any(TransactionStatus.class));
    }

    @Test
    void updateWritesNullOptionalFieldsWithoutTouchingOperationId() {
        TeaRecord existing = savedRecord();
        existing.setBrand("旧品牌");
        existing.setComment("旧评价");
        existing.setPrice(new BigDecimal("15.00"));
        existing.setImages("[\"/uploads/records/old.jpg\"]");
        when(teaRecordMapper.selectOwnedByIdForUpdate(7L, 42L)).thenReturn(existing);
        when(teaRecordMapper.update(any(), any())).thenReturn(1);
        TeaRecordSaveRequest update = new TeaRecordSaveRequest(
                "白毫银针", "白茶", "", "线上购买", null, null, 5, "", List.of(), "another_op_12345678"
        );

        service.update(7L, 42L, update);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<TeaRecord>> captor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(teaRecordMapper).update(org.mockito.ArgumentMatchers.isNull(), captor.capture());
        assertThat(captor.getValue().getSqlSet())
                .contains("brand", "price", "brew_temp", "comment", "images")
                .doesNotContain("operation_id");
        assertThat(captor.getValue().getParamNameValuePairs().values()).containsNull();
        assertThat(existing.getOperationId()).isEqualTo(OPERATION_ID);
        verify(teaRecordMapper, never()).insert(any(TeaRecord.class));
        verifyNoInteractions(pointService);
    }

    @Test
    void createBindsOwnedActiveImagesAndRefreshesTheirRetention() {
        String storageName = "11111111-1111-4111-8111-111111111111.png";
        when(uploadFileMapper.lockForBinding(List.of(storageName))).thenReturn(List.of(
                managedFile(1L, 7L, storageName, UploadFile.ACTIVE)));
        when(teaRecordMapper.insert(any(TeaRecord.class))).thenAnswer(invocation -> {
            TeaRecord inserted = invocation.getArgument(0);
            inserted.setId(100L);
            return 1;
        });
        when(uploadFileMapper.touchActiveByIds(eq(7L), eq(List.of(1L)), any(LocalDateTime.class))).thenReturn(1);

        TeaRecordVO result = service.create(7L, contentWithImages(null, List.of("/uploads/records/" + storageName)));

        assertThat(result.id()).isEqualTo(100L);
        verify(uploadFileReferenceMapper).insert(eq(1L), eq(100L), any(LocalDateTime.class));
        verify(uploadFileMapper).touchActiveByIds(eq(7L), eq(List.of(1L)), any(LocalDateTime.class));
        verify(pointService).rewardDailyTeaRecord(7L, 100L);
    }

    @Test
    void createRejectsSomeoneElsesImageAndNeverInsertsRecordOrReference() {
        String storageName = "22222222-2222-4222-8222-222222222222.jpg";
        when(uploadFileMapper.lockForBinding(List.of(storageName))).thenReturn(List.of(
                managedFile(2L, 8L, storageName, UploadFile.ACTIVE)));
        TeaRecordSaveRequest request = contentWithImages(null, List.of("/uploads/records/" + storageName));

        assertThatThrownBy(() -> service.create(7L, request))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getCode()).isEqualTo(400));

        verify(teaRecordMapper, never()).insert(any(TeaRecord.class));
        verifyNoInteractions(uploadFileReferenceMapper, pointService);
        verify(uploadFileMapper, never()).touchActiveByIds(anyLong(), any(), any());
    }

    @Test
    void createRejectsImageBeingCleanedUpInsteadOfBindingItAgain() {
        String storageName = "33333333-3333-4333-8333-333333333333.webp";
        when(uploadFileMapper.lockForBinding(List.of(storageName))).thenReturn(List.of(
                managedFile(3L, 7L, storageName, UploadFile.DELETE_PENDING)));
        TeaRecordSaveRequest request = contentWithImages(null, List.of("/uploads/records/" + storageName));

        assertThatThrownBy(() -> service.create(7L, request))
                .isInstanceOf(BizException.class)
                .hasMessage("图片无效、无权使用或已过期，请重新上传");

        verify(teaRecordMapper, never()).insert(any(TeaRecord.class));
        verifyNoInteractions(uploadFileReferenceMapper, pointService);
    }

    @Test
    void updateReplacesReferencesAndRefreshesBothNewAndRemovedImages() {
        TeaRecord existing = savedRecord();
        existing.setImages("[\"/uploads/records/first.jpg\",\"/uploads/records/second.jpg\"]");
        String second = "44444444-4444-4444-8444-444444444444.jpg";
        String third = "55555555-5555-4555-8555-555555555555.jpg";
        String fourth = "66666666-6666-4666-8666-666666666666.jpg";
        when(teaRecordMapper.selectOwnedByIdForUpdate(7L, 42L)).thenReturn(existing);
        when(uploadFileReferenceMapper.selectFileIdsByRecordId(42L)).thenReturn(List.of(1L, 2L));
        when(uploadFileMapper.lockForBinding(List.of(third, fourth))).thenReturn(List.of(
                managedFile(3L, 7L, third, UploadFile.ACTIVE),
                managedFile(4L, 7L, fourth, UploadFile.ACTIVE)));
        when(uploadFileMapper.touchActiveByIds(eq(7L), any(), any(LocalDateTime.class))).thenReturn(4);
        when(teaRecordMapper.update(any(), any())).thenReturn(1);
        TeaRecordSaveRequest request = contentWithImages(null,
                List.of("/uploads/records/" + third, "/uploads/records/" + fourth));

        service.update(7L, 42L, request);

        verify(uploadFileReferenceMapper).delete(42L, 1L);
        verify(uploadFileReferenceMapper).delete(42L, 2L);
        verify(uploadFileReferenceMapper).insert(eq(3L), eq(42L), any(LocalDateTime.class));
        verify(uploadFileReferenceMapper).insert(eq(4L), eq(42L), any(LocalDateTime.class));
        // 移除的旧图片也续期，避免它们因更新时间仍很旧而在本次保存后立刻被回收。
        verify(uploadFileMapper).touchActiveByIds(eq(7L), eq(List.of(1L, 2L, 3L, 4L)), any(LocalDateTime.class));
        assertThat(existing.getImages()).contains("55555555", "66666666").doesNotContain("first.jpg", "second.jpg");
        verifyNoInteractions(pointService);
    }

    @Test
    void updateRejectsAReplacementOwnedByAnotherUserBeforeChangingReferences() {
        TeaRecord existing = savedRecord();
        String foreign = "77777777-7777-4777-8777-777777777777.png";
        when(teaRecordMapper.selectOwnedByIdForUpdate(7L, 42L)).thenReturn(existing);
        when(uploadFileReferenceMapper.selectFileIdsByRecordId(42L)).thenReturn(List.of(1L));
        when(uploadFileMapper.lockForBinding(List.of(foreign))).thenReturn(List.of(
                managedFile(8L, 99L, foreign, UploadFile.ACTIVE)));
        TeaRecordSaveRequest request = contentWithImages(null, List.of("/uploads/records/" + foreign));

        assertThatThrownBy(() -> service.update(7L, 42L, request))
                .isInstanceOf(BizException.class)
                .hasMessage("图片无效、无权使用或已过期，请重新上传");

        verify(uploadFileReferenceMapper, never()).delete(anyLong(), anyLong());
        verify(uploadFileReferenceMapper, never()).insert(anyLong(), anyLong(), any());
        verify(teaRecordMapper, never()).update(any(), any());
    }

    @Test
    void deleteRemovesReferencesAndStartsRetentionFromNowWithoutDeletingImageFiles() {
        TeaRecord existing = savedRecord();
        when(teaRecordMapper.selectOwnedByIdForUpdate(7L, 42L)).thenReturn(existing);
        when(uploadFileReferenceMapper.selectFileIdsByRecordId(42L)).thenReturn(List.of(1L, 2L));
        when(uploadFileMapper.touchActiveByIds(eq(7L), eq(List.of(1L, 2L)), any(LocalDateTime.class)))
                .thenReturn(2);
        when(teaRecordMapper.deleteById(42L)).thenReturn(1);

        assertThat(service.delete(7L, 42L)).isTrue();

        verify(uploadFileReferenceMapper).deleteByRecordId(42L);
        verify(uploadFileMapper).touchActiveByIds(eq(7L), eq(List.of(1L, 2L)), any(LocalDateTime.class));
        verify(teaRecordMapper).deleteById(42L);
        verify(teaRecordMapper, never()).update(any(), any());
        verifyNoInteractions(pointService);
    }

    @Test
    void failedRecordDeleteThrowsSoReferencesRollBackInsteadOfBeingCommitted() {
        when(teaRecordMapper.selectOwnedByIdForUpdate(7L, 42L)).thenReturn(savedRecord());
        when(teaRecordMapper.deleteById(42L)).thenReturn(0);

        assertThatThrownBy(() -> service.delete(7L, 42L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("删除品茶记录失败");

        verify(uploadFileReferenceMapper).deleteByRecordId(42L);
        // 事务代理由 Spring 代理提供；真实 MySQL 测试验证异常后引用删除会整体回滚。
    }

    private static TeaRecord savedRecord() {
        TeaRecord existing = new TeaRecord();
        existing.setId(42L);
        existing.setUserId(7L);
        existing.setOperationId(OPERATION_ID);
        existing.setTeaName("西湖龙井");
        existing.setCategory("绿茶");
        existing.setBrand("狮峰");
        existing.setAcquisitionMethod("线上购买");
        existing.setPrice(new BigDecimal("12.50"));
        existing.setBrewTemp(85);
        existing.setRating(5);
        existing.setComment("豆香明显");
        existing.setImages("[\"/uploads/records/a.jpg\"]");
        return existing;
    }

    private static TeaRecordSaveRequest sameContent(String operationId) {
        return new TeaRecordSaveRequest(
                " 西湖龙井 ", "绿茶", " 狮峰 ", "线上购买", new BigDecimal("12.5"), 85, 5,
                " 豆香明显 ", List.of("/uploads/records/a.jpg"), operationId
        );
    }

    private static TeaRecordSaveRequest contentWithImages(String operationId, List<String> images) {
        return new TeaRecordSaveRequest(
                "西湖龙井", "绿茶", "狮峰", "线上购买", new BigDecimal("12.5"), 85, 5,
                "豆香明显", images, operationId
        );
    }

    private static UploadFile managedFile(Long id, Long owner, String storageName, String status) {
        UploadFile file = new UploadFile();
        file.setId(id);
        file.setOwnerUserId(owner);
        file.setStorageName(storageName);
        file.setStatus(status);
        return file;
    }
}
