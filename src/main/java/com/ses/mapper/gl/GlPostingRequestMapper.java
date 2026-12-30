package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlPostingRequest;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface GlPostingRequestMapper extends BaseMapper<GlPostingRequest> {

    @Select("SELECT * FROM t_gl_posting_request WHERE id = #{id} FOR UPDATE")
    GlPostingRequest selectByIdForUpdate(@Param("id") Long id);

    // ---- 元データの行 lock（GL-R02 / GL-R03）。論理削除済みでも取消は動くため deleted_flag では絞らない ----

    @Select("SELECT id FROM t_invoice WHERE id = #{id} FOR UPDATE")
    Long lockInvoiceSource(@Param("id") Long id);

    @Select("SELECT id FROM t_invoice_payment WHERE id = #{id} FOR UPDATE")
    Long lockInvoicePaymentSource(@Param("id") Long id);

    @Select("SELECT invoice_id FROM t_invoice_payment WHERE id = #{id}")
    Long selectInvoiceIdOfPayment(@Param("id") Long id);

    @Select("SELECT id FROM t_bp_payment WHERE id = #{id} FOR UPDATE")
    Long lockBpPaymentSource(@Param("id") Long id);

    @Select("SELECT id FROM t_expense_request WHERE id = #{id} FOR UPDATE")
    Long lockExpenseSource(@Param("id") Long id);

    /** 同じ元データの、この依頼より前に作られた処理中の依頼の件数（GL-R03）。 */
    @Select("<script>SELECT COUNT(*) FROM t_gl_posting_request "
            + "WHERE tenant_id = #{tenantId} AND source_type = #{sourceType} AND source_id = #{sourceId} "
            + "AND source_event IN <foreach collection='events' item='e' open='(' separator=',' close=')'>#{e}</foreach> "
            + "AND status = 'PROCESSING' AND id &lt; #{beforeId}</script>")
    long countOlderProcessing(@Param("tenantId") String tenantId,
                              @Param("sourceType") String sourceType,
                              @Param("sourceId") Long sourceId,
                              @Param("events") List<String> events,
                              @Param("beforeId") Long beforeId);

    /** 期間内で、まだ仕訳になっていない（PENDING / PROCESSING）依頼の件数。法人未確定の依頼も含める（GL-R05）。 */
    @Select("SELECT COUNT(*) FROM t_gl_posting_request WHERE tenant_id = #{tenantId} "
            + "AND (legal_entity_id = #{legalEntityId} OR legal_entity_id IS NULL) "
            + "AND work_month BETWEEN #{fromMonth} AND #{toMonth} AND status IN ('PENDING', 'PROCESSING')")
    long countUnfinished(@Param("tenantId") String tenantId,
                         @Param("legalEntityId") Long legalEntityId,
                         @Param("fromMonth") String fromMonth,
                         @Param("toMonth") String toMonth);

    /** この依頼より前に作られ、まだ終わっていない入金振替の依頼（入金の取消が追い越さないための確認。GL-R03）。 */
    @Select("SELECT * FROM t_gl_posting_request WHERE tenant_id = #{tenantId} AND source_type = #{sourceType} "
            + "AND status IN ('PENDING', 'PROCESSING') AND id < #{beforeId} ORDER BY id ASC")
    List<GlPostingRequest> selectOlderUnfinishedTransfers(@Param("tenantId") String tenantId,
                                                          @Param("sourceType") String sourceType,
                                                          @Param("beforeId") Long beforeId);

    @Select("SELECT COALESCE(MAX(event_seq), 0) FROM t_gl_posting_request "
            + "WHERE tenant_id = #{tenantId} AND source_type = #{sourceType} "
            + "AND source_id = #{sourceId} AND source_event = #{sourceEvent}")
    int selectMaxSeq(@Param("tenantId") String tenantId,
                     @Param("sourceType") String sourceType,
                     @Param("sourceId") Long sourceId,
                     @Param("sourceEvent") String sourceEvent);

    @Select("SELECT * FROM t_gl_posting_request "
            + "WHERE tenant_id = #{tenantId} AND status = 'PENDING' "
            + "AND (next_attempt_at IS NULL OR next_attempt_at <= #{now}) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<GlPostingRequest> selectDuePending(@Param("tenantId") String tenantId,
                                            @Param("now") LocalDateTime now,
                                            @Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM t_gl_posting_request "
            + "WHERE tenant_id = #{tenantId} AND source_type = #{sourceType} "
            + "AND source_id = #{sourceId} AND source_event = #{sourceEvent} "
            + "AND status IN ('PENDING', 'PROCESSING', 'POSTED')")
    long countActiveOrPosted(@Param("tenantId") String tenantId,
                             @Param("sourceType") String sourceType,
                             @Param("sourceId") Long sourceId,
                             @Param("sourceEvent") String sourceEvent);

    @Select("SELECT id FROM t_gl_posting_request "
            + "WHERE tenant_id = #{tenantId} AND source_type = #{sourceType} "
            + "AND source_id = #{sourceId} AND source_event = #{sourceEvent} "
            + "AND event_seq = #{eventSeq} LIMIT 1")
    Long findIdByKey(@Param("tenantId") String tenantId,
                     @Param("sourceType") String sourceType,
                     @Param("sourceId") Long sourceId,
                     @Param("sourceEvent") String sourceEvent,
                     @Param("eventSeq") int eventSeq);

    @Select("SELECT * FROM t_gl_posting_request "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} "
            + "ORDER BY id DESC LIMIT #{limit}")
    List<GlPostingRequest> selectRecentByEntity(@Param("tenantId") String tenantId,
                                                @Param("legalEntityId") Long legalEntityId,
                                                @Param("limit") int limit);

    /** 処理途中でプロセスが停止した PROCESSING 行を PENDING へ戻す（中1）。 */
    @Update("UPDATE t_gl_posting_request SET status = 'PENDING', updated_at = #{now} "
            + "WHERE tenant_id = #{tenantId} AND status = 'PROCESSING' AND updated_at < #{cutoff}")
    int recoverStaleProcessing(@Param("tenantId") String tenantId,
                               @Param("cutoff") LocalDateTime cutoff,
                               @Param("now") LocalDateTime now);

    /** 法人未確定（legal_entity_id IS NULL）の行も管理者が確認できるよう含めて取得する（中2）。 */
    @Select("SELECT * FROM t_gl_posting_request "
            + "WHERE tenant_id = #{tenantId} AND (legal_entity_id = #{legalEntityId} OR legal_entity_id IS NULL) "
            + "ORDER BY id DESC LIMIT #{limit}")
    List<GlPostingRequest> selectRecentByEntityIncludingUnassigned(@Param("tenantId") String tenantId,
                                                                   @Param("legalEntityId") Long legalEntityId,
                                                                   @Param("limit") int limit);
}
