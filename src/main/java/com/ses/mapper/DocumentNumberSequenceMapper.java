package com.ses.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 見積番号・注文番号を、種類と月ごとの行 lock で採番する（#1854）。 */
@Mapper
public interface DocumentNumberSequenceMapper {

    @Insert("INSERT INTO t_document_number_sequence (number_type, number_month, last_number) "
            + "VALUES (#{numberType}, #{numberMonth}, #{initialNumber}) "
            + "ON DUPLICATE KEY UPDATE last_number = GREATEST(last_number, #{initialNumber})")
    int ensureRow(@Param("numberType") String numberType, @Param("numberMonth") String numberMonth,
                  @Param("initialNumber") long initialNumber);

    @Update("UPDATE t_document_number_sequence SET last_number = last_number + 1, "
            + "updated_at = CURRENT_TIMESTAMP WHERE number_type = #{numberType} AND number_month = #{numberMonth}")
    int increment(@Param("numberType") String numberType, @Param("numberMonth") String numberMonth);

    @Select("SELECT last_number FROM t_document_number_sequence "
            + "WHERE number_type = #{numberType} AND number_month = #{numberMonth}")
    Long selectLastNumber(@Param("numberType") String numberType, @Param("numberMonth") String numberMonth);
}
