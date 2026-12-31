package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.OneOnOneRequest;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** t_one_on_one_request 。 */
@Mapper
public interface OneOnOneRequestMapper extends BaseMapper<OneOnOneRequest> {

    /** 機密メモ保存の直列化用（#1695）。deleted_flag の有無は selectById と同じ扱いにする。 */
    @Select("SELECT * FROM t_one_on_one_request WHERE id = #{id} FOR UPDATE")
    OneOnOneRequest selectByIdForUpdate(@Param("id") Long id);
}
