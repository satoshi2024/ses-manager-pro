package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.FormIssueHistory;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 帳票発行履歴（#858）。加算は upsert の原子更新で行い、並行発行でも
 * 回数が欠けたり二重に初回になったりしない。snapshot は未取得
 * （snapshot_captured=0）の行だけを埋め、取得済みは上書きしない。
 */
@Mapper
public interface FormIssueHistoryMapper extends BaseMapper<FormIssueHistory> {

    @Select("""
            SELECT * FROM t_form_issue_history
            WHERE tenant_id = #{tenantId} AND form_type = #{formType} AND form_id = #{formId}
            """)
    FormIssueHistory selectByForm(@Param("tenantId") String tenantId,
                                  @Param("formType") String formType,
                                  @Param("formId") Long formId);

    /**
     * 発行を1回記録する。初回は行を作り snapshot を固定し、2回目以降は
     * 回数と直近発行日時だけを進める（初回発行日時と snapshot は不変）。
     */
    @Insert("""
            INSERT INTO t_form_issue_history
                (tenant_id, form_type, form_id, issue_count, first_issued_at, last_issued_at,
                 staff_name_snapshot, basic_contract_name_snapshot, basic_contract_date_snapshot,
                 snapshot_captured)
            VALUES
                (#{tenantId}, #{formType}, #{formId}, 1, #{issuedAt}, #{issuedAt},
                 #{staffName}, #{basicContractName}, #{basicContractDate}, 1)
            ON DUPLICATE KEY UPDATE
                issue_count = issue_count + 1,
                first_issued_at = COALESCE(first_issued_at, #{issuedAt}),
                last_issued_at = #{issuedAt},
                staff_name_snapshot = CASE WHEN snapshot_captured = 1 THEN staff_name_snapshot ELSE #{staffName} END,
                basic_contract_name_snapshot = CASE WHEN snapshot_captured = 1
                    THEN basic_contract_name_snapshot ELSE #{basicContractName} END,
                basic_contract_date_snapshot = CASE WHEN snapshot_captured = 1
                    THEN basic_contract_date_snapshot ELSE #{basicContractDate} END,
                snapshot_captured = 1
            """)
    int claimIssue(@Param("tenantId") String tenantId,
                   @Param("formType") String formType,
                   @Param("formId") Long formId,
                   @Param("issuedAt") LocalDateTime issuedAt,
                   @Param("staffName") String staffName,
                   @Param("basicContractName") String basicContractName,
                   @Param("basicContractDate") LocalDate basicContractDate);

    /**
     * snapshot だけを固定し、発行回数は数えない（PR #961 高2）。
     * PDFを渡さない発行（BP注文書の発行操作）で担当者名等を固定するために使う。
     * 最初の交付（ダウンロード）で {@link #claimIssue} が回数1・初回発行日時を刻む。
     * 取得済み snapshot は上書きせず、既存の回数・発行日時にも触らない。
     */
    @Insert("""
            INSERT INTO t_form_issue_history
                (tenant_id, form_type, form_id, issue_count, first_issued_at, last_issued_at,
                 staff_name_snapshot, basic_contract_name_snapshot, basic_contract_date_snapshot,
                 snapshot_captured)
            VALUES
                (#{tenantId}, #{formType}, #{formId}, 0, NULL, NULL,
                 #{staffName}, #{basicContractName}, #{basicContractDate}, 1)
            ON DUPLICATE KEY UPDATE
                staff_name_snapshot = CASE WHEN snapshot_captured = 1 THEN staff_name_snapshot ELSE #{staffName} END,
                basic_contract_name_snapshot = CASE WHEN snapshot_captured = 1
                    THEN basic_contract_name_snapshot ELSE #{basicContractName} END,
                basic_contract_date_snapshot = CASE WHEN snapshot_captured = 1
                    THEN basic_contract_date_snapshot ELSE #{basicContractDate} END,
                snapshot_captured = 1
            """)
    int captureSnapshot(@Param("tenantId") String tenantId,
                        @Param("formType") String formType,
                        @Param("formId") Long formId,
                        @Param("staffName") String staffName,
                        @Param("basicContractName") String basicContractName,
                        @Param("basicContractDate") LocalDate basicContractDate);

    /**
     * 記録した発行を取り消す（PDF生成・交付が失敗したときの補償）。
     * 回数が1に戻る場合は行ごと消し、次回を初回として snapshot を取り直す。
     */
    @Update("""
            UPDATE t_form_issue_history
            SET issue_count = issue_count - 1
            WHERE tenant_id = #{tenantId} AND form_type = #{formType} AND form_id = #{formId}
              AND issue_count > 1
            """)
    int compensateIssue(@Param("tenantId") String tenantId,
                        @Param("formType") String formType,
                        @Param("formId") Long formId);

    @org.apache.ibatis.annotations.Delete("""
            DELETE FROM t_form_issue_history
            WHERE tenant_id = #{tenantId} AND form_type = #{formType} AND form_id = #{formId}
              AND issue_count <= 1
            """)
    int deleteIfFirstIssue(@Param("tenantId") String tenantId,
                           @Param("formType") String formType,
                           @Param("formId") Long formId);
}
