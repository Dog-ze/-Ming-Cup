package com.example.backend.mapper;

import com.example.backend.entity.UploadFile;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface UploadFileMapper {
    @Insert("""
            INSERT INTO upload_file
                (owner_user_id, storage_name, extension, content_type, size_bytes, status, created_at, updated_at)
            VALUES
                (#{ownerUserId}, #{storageName}, #{extension}, #{contentType}, #{sizeBytes}, #{status}, #{createdAt}, #{updatedAt})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(UploadFile file);

    @Select("SELECT * FROM upload_file WHERE id = #{id}")
    UploadFile selectById(@Param("id") Long id);

    @Select("SELECT * FROM upload_file WHERE storage_name = #{storageName}")
    UploadFile selectByStorageName(@Param("storageName") String storageName);

    @Select("""
            SELECT f.* FROM upload_file f
            WHERE f.status = 'RESERVED' AND f.updated_at <= #{eligibleBefore}
              AND NOT EXISTS (SELECT 1 FROM upload_file_reference r WHERE r.file_id = f.id)
            ORDER BY f.id LIMIT #{limit}
            """)
    List<UploadFile> selectStaleReserved(
            @Param("eligibleBefore") LocalDateTime eligibleBefore,
            @Param("limit") int limit
    );

    @Select("""
            SELECT f.* FROM upload_file f
            WHERE f.status = 'ACTIVE' AND f.updated_at <= #{eligibleBefore}
              AND NOT EXISTS (SELECT 1 FROM upload_file_reference r WHERE r.file_id = f.id)
            ORDER BY f.id LIMIT #{limit}
            """)
    List<UploadFile> selectStaleActive(
            @Param("eligibleBefore") LocalDateTime eligibleBefore,
            @Param("limit") int limit
    );

    // 也列出已有引用的 PENDING 行，供清理器在锁内复核并恢复 ACTIVE，绝不直接删除。
    @Select("""
            SELECT * FROM upload_file
            WHERE status = 'DELETE_PENDING' AND updated_at <= #{eligibleBefore}
            ORDER BY id LIMIT #{limit}
            """)
    List<UploadFile> selectRetryablePending(
            @Param("eligibleBefore") LocalDateTime eligibleBefore,
            @Param("limit") int limit
    );

    /**
     * 条件认领是清理与绑定之间的第一道互斥。更新同时刷新 updated_at 并记录尝试次数，
     * 所以第二次清理在第一次提交后看不到 old 状态，失败后也要等重试间隔。
     */
    @Update("""
            UPDATE upload_file
            SET status = 'DELETE_PENDING', updated_at = #{now}, last_cleanup_attempt_at = #{now},
                cleanup_attempts = cleanup_attempts + 1
            WHERE id = #{id} AND status = #{expectedStatus} AND updated_at <= #{eligibleBefore}
            """)
    int claim(
            @Param("id") Long id,
            @Param("expectedStatus") String expectedStatus,
            @Param("eligibleBefore") LocalDateTime eligibleBefore,
            @Param("now") LocalDateTime now
    );

    @Select("SELECT * FROM upload_file WHERE id = #{id} FOR UPDATE")
    UploadFile selectByIdForUpdate(@Param("id") Long id);

    /** 保存记录时锁住候选行（包括非本人/非 ACTIVE 行），随后由事务服务逐项核对归属和状态。 */
    @Select("""
            <script>
            SELECT * FROM upload_file
            WHERE storage_name IN
            <foreach collection="storageNames" item="storageName" open="(" separator="," close=")">#{storageName}</foreach>
            ORDER BY storage_name FOR UPDATE
            </script>
            """)
    List<UploadFile> lockForBinding(@Param("storageNames") List<String> storageNames);

    @Update("""
            <script>
            UPDATE upload_file SET updated_at = #{now}
            WHERE owner_user_id = #{ownerUserId} AND status = 'ACTIVE'
              AND id IN
              <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    int touchActiveByIds(
            @Param("ownerUserId") Long ownerUserId,
            @Param("ids") List<Long> ids,
            @Param("now") LocalDateTime now
    );

    @Update("""
            UPDATE upload_file SET status = 'ACTIVE', updated_at = #{now}
            WHERE id = #{id} AND status = 'DELETE_PENDING'
            """)
    int restoreFromPending(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE upload_file SET status = 'ACTIVE', updated_at = #{now}
            WHERE id = #{id} AND owner_user_id = #{ownerUserId} AND status = 'RESERVED'
            """)
    int activateReserved(
            @Param("id") Long id,
            @Param("ownerUserId") Long ownerUserId,
            @Param("now") LocalDateTime now
    );

    @Update("""
            UPDATE upload_file SET status = 'FAILED', updated_at = #{now}
            WHERE id = #{id} AND owner_user_id = #{ownerUserId} AND status = 'RESERVED'
            """)
    int failReserved(
            @Param("id") Long id,
            @Param("ownerUserId") Long ownerUserId,
            @Param("now") LocalDateTime now
    );

    @Update("""
            UPDATE upload_file SET status = 'DELETED', deleted_at = #{now}, updated_at = #{now}
            WHERE id = #{id} AND status = 'DELETE_PENDING'
            """)
    int finalizeDeleted(@Param("id") Long id, @Param("now") LocalDateTime now);
}
