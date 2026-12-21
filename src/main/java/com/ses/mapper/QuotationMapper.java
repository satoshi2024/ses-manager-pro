package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.Quotation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface QuotationMapper extends BaseMapper<Quotation> {

    /** 論理削除済みも含む採番用の最大見積番号。 */
    @Select("SELECT MAX(quotation_no) FROM t_quotation WHERE quotation_no LIKE CONCAT(#{prefix}, '%')")
    String selectMaxQuotationNoIncludingDeleted(@Param("prefix") String prefix);

    @Select("SELECT * FROM t_quotation WHERE id = #{id} AND deleted_flag = 0 FOR UPDATE")
    Quotation selectByIdForUpdate(@Param("id") Long id);

    /** 商機変換の冪等判定用。論理削除済みも含めてsourceを一意に解決する。 */
    @Select("SELECT * FROM t_quotation WHERE source_opportunity_id = #{opportunityId} LIMIT 1")
    Quotation selectBySourceOpportunityIdIncludingDeleted(@Param("opportunityId") Long opportunityId);

    /**
     * 発行日の固定（#825）。未設定のときだけ当日を入れる条件付き更新で、
     * 並行するPDF生成・提出済遷移でも先に固定した日付を上書きしない。
     * versionは進めない（発行日の固定は承認snapshotの金額・状態を変えないため）。
     */
    @org.apache.ibatis.annotations.Update("UPDATE t_quotation SET issued_date = #{issuedDate} "
            + "WHERE id = #{id} AND issued_date IS NULL AND deleted_flag = 0")
    int updateIssuedDateIfNull(@Param("id") Long id,
                               @Param("issuedDate") java.time.LocalDate issuedDate);
}
