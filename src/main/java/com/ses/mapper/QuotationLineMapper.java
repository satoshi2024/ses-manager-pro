package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.QuotationLine;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 見積明細マッパー（#825）。 */
@Mapper
public interface QuotationLineMapper extends BaseMapper<QuotationLine> {

    /** 見積の明細を明細番号順に返す（論理削除済みは除く）。 */
    @Select("SELECT * FROM t_quotation_line WHERE quotation_id = #{quotationId} "
            + "AND deleted_flag = 0 ORDER BY line_no, id")
    List<QuotationLine> selectByQuotationId(@Param("quotationId") Long quotationId);

    /** 見積ごとの月額税抜合計（一覧表示用にまとめて引く）。 */
    @Select("<script>SELECT quotation_id AS quotationId, SUM(unit_price) AS total "
            + "FROM t_quotation_line WHERE deleted_flag = 0 AND quotation_id IN "
            + "<foreach collection='quotationIds' item='quotationId' open='(' separator=',' close=')'>"
            + "#{quotationId}</foreach> GROUP BY quotation_id</script>")
    java.util.List<java.util.Map<String, Object>> selectTotalsByQuotationIds(
            @Param("quotationIds") java.util.Collection<Long> quotationIds);

    /**
     * 差替時の物理削除。論理削除だと (quotation_id, line_no) のUNIQUEと
     * 新明細のline_noが衝突するため、注文明細（SalesOrderLineMapper）と同じ方式。
     * 契約が結び付いた明細は受注後に編集できないため、ここで消える明細に契約は無い。
     */
    @Delete("DELETE FROM t_quotation_line WHERE quotation_id = #{quotationId}")
    int deletePhysicalByQuotationId(@Param("quotationId") Long quotationId);
}
