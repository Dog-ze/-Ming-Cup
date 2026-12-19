package com.example.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.backend.entity.Questionnaire;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface QuestionnaireMapper extends BaseMapper<Questionnaire> {
    /**
     * 锁定用户行，串行化同一用户的问卷提交。
     * 锁顺序约定：user -> user_point_account -> user_point_transaction。
     */
    @Select("SELECT id FROM `user` WHERE id = #{userId} FOR UPDATE")
    Long lockUser(@Param("userId") Long userId);

    /**
     * 在已取得同一用户的行锁后读取当前问卷；尚未提交过时返回 null。
     * 不锁定不存在的问卷记录，避免不同用户首次提交时互相持有所属唯一索引的间隙锁。
     */
    @Select("SELECT * FROM questionnaire WHERE user_id = #{userId}")
    Questionnaire selectByUserId(@Param("userId") Long userId);
}
