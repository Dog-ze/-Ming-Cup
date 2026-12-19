package com.example.backend.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface UploadFileReferenceMapper {
    @Insert("""
            INSERT INTO upload_file_reference (file_id, record_id, created_at)
            VALUES (#{fileId}, #{recordId}, #{createdAt})
            """)
    int insert(
            @Param("fileId") Long fileId,
            @Param("recordId") Long recordId,
            @Param("createdAt") LocalDateTime createdAt
    );

    @Select("SELECT COUNT(*) FROM upload_file_reference WHERE file_id = #{fileId}")
    long countByFileId(@Param("fileId") Long fileId);

    @Select("SELECT record_id FROM upload_file_reference WHERE file_id = #{fileId} ORDER BY record_id")
    List<Long> selectRecordIdsByFileId(@Param("fileId") Long fileId);

    @Select("SELECT file_id FROM upload_file_reference WHERE record_id = #{recordId} ORDER BY file_id")
    List<Long> selectFileIdsByRecordId(@Param("recordId") Long recordId);

    @Delete("DELETE FROM upload_file_reference WHERE record_id = #{recordId} AND file_id = #{fileId}")
    int delete(@Param("recordId") Long recordId, @Param("fileId") Long fileId);

    @Delete("DELETE FROM upload_file_reference WHERE record_id = #{recordId}")
    int deleteByRecordId(@Param("recordId") Long recordId);
}
