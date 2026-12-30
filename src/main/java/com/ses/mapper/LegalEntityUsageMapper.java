package com.ses.mapper;

import com.ses.dto.organization.LegalEntityUsageCount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 業務の記録に付いている法人の番号の照会（読取りだけ）。
 *
 * <p>法人のマスタは無く、{@code m_organization_unit.legal_entity_id} が番号の正本である。組織の番号を付け替えると、付替えの前の
 * 番号を持つ記録（顧客・要員・勤怠・連携等）は法人の境界で見えなくなる（{@code LEGAL_ENTITY_MISMATCH}）ため、全ての組織へ同じ番号を
 * 割り当てる操作（{@code OrganizationLegalEntityService}）が、別の番号の記録が残っていないことをここで確かめる。</p>
 *
 * <p>番号の列を持つ表を migration で足した時は、{@code countOtherLegalEntity} に足すか、数えない理由を
 * {@code LegalEntityUsageInventoryTest} に書く（試験が migration を走査して突き合わせる）。</p>
 */
@Mapper
public interface LegalEntityUsageMapper {

    /**
     * 指定した番号と違う法人の番号を持つ記録の件数を区分ごとに返す（番号の無い記録は数えない）。休日の表は削除できないため、無効にした
     * 表は数えない（数えると、誤った番号で表を作った後は付け替えられなくなる。無効の表はどの計算も読まない）。
     */
    @Select("""
            SELECT category, SUM(record_count) AS recordCount
            FROM (
              SELECT 'CUSTOMER' AS category, COUNT(*) AS record_count FROM m_customer
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'ENGINEER', COUNT(*) FROM t_engineer
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'PROJECT', COUNT(*) FROM t_project
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'CONTRACT', COUNT(*) FROM t_contract
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'INVOICE', COUNT(*) FROM t_invoice
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'SALES', COUNT(*) FROM t_lead
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'SALES', COUNT(*) FROM t_opportunity
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'SALES', COUNT(*) FROM t_sales_order
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'INTAKE', COUNT(*) FROM t_resume_ingestion
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'INTAKE', COUNT(*) FROM t_project_ingestion
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'INTAKE', COUNT(*) FROM t_bp_availability
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'INTAKE', COUNT(*) FROM t_bp_availability_ingestion
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'ATTENDANCE', COUNT(*) FROM t_employee_attendance
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'ATTENDANCE', COUNT(*) FROM t_attendance_month
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'ATTENDANCE', COUNT(*) FROM t_leave_request
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'ATTENDANCE', COUNT(*) FROM t_leave_ledger
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'ATTENDANCE', COUNT(*) FROM m_overtime_agreement
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'CALENDAR', COUNT(*) FROM m_work_calendar
               WHERE deleted_flag = 0 AND status <> '無効' AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'INTEGRATION', COUNT(*) FROM m_integration_connection
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'INTEGRATION', COUNT(*) FROM t_integration_job
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'INTEGRATION', COUNT(*) FROM t_digital_invoice
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'INTEGRATION', COUNT(*) FROM t_peppol_participant
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'INTEGRATION', COUNT(*) FROM m_api_client
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'ACCOUNT', COUNT(*) FROM t_external_account_reference
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'ASSET', COUNT(*) FROM m_asset
               WHERE deleted_flag = 0 AND owner_company_id <> #{legalEntityId}
              UNION ALL SELECT 'DOCUMENT', COUNT(*) FROM t_document
               WHERE deleted_flag = 0 AND legal_entity_id <> '' AND legal_entity_id <> CONCAT('', #{legalEntityId})
              UNION ALL SELECT 'IMPORT', COUNT(*) FROM t_import_job
               WHERE legal_entity_id <> '' AND legal_entity_id <> CONCAT('', #{legalEntityId})
              UNION ALL SELECT 'AI', COUNT(*) FROM t_ai_recommendation_run
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'RETENTION', COUNT(*) FROM m_retention_policy
               WHERE status IN ('CANDIDATE', 'CURRENT') AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'ISSUER_PROFILE', COUNT(*) FROM t_issuer_profile
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'ISSUER_PROFILE', COUNT(*) FROM t_issuer_bank_account
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'BP_ORDER', COUNT(*) FROM t_bp_order
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'ISSUER_PROFILE', COUNT(*) FROM m_dispatch_office
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'LABOR', COUNT(*) FROM t_labor_condition
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'LABOR', COUNT(*) FROM m_labor_condition_template
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'LABOR', COUNT(*) FROM m_labor_workplace
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM m_gl_setting
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_period
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM m_gl_account
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_draft
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_entry
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_entry_attachment
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_period_month
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_auto_journal_pending
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM m_gl_template
               WHERE legal_entity_id IS NOT NULL AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM m_gl_posting_rule
               WHERE legal_entity_id > 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_posting_request
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM m_gl_expense_category
               WHERE legal_entity_id > 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM m_gl_freee_account_mapping
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_freee_trial_snapshot
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_freee_journal_import
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_freee_comparison
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_freee_diff_reason
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_bank_statement_import
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_bank_statement_line
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_bank_statement_line_link
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM m_bank_rule
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_bank_deposit
               WHERE legal_entity_id IS NOT NULL AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_fixed_asset
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_fixed_asset_depreciation
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_deferral_schedule
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_statement
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_statement_note
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_carry_forward
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_etax_form_row
               WHERE deleted_flag = 0 AND legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_etax_export
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_audit_export
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_eltax_asset_export
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_eltax_asset_export_line
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_ledger_switch
               WHERE legal_entity_id <> #{legalEntityId}
              UNION ALL SELECT 'GENERAL_LEDGER', COUNT(*) FROM t_gl_switch_check
               WHERE legal_entity_id <> #{legalEntityId}
            ) usages
            GROUP BY category
            HAVING SUM(record_count) > 0
            ORDER BY category
            """)
    List<LegalEntityUsageCount> countOtherLegalEntity(@Param("legalEntityId") Long legalEntityId);

    /**
     * 法人の番号がまだ無い記録の件数を区分ごとに返す（割当ての画面の案内。この操作は埋めない）。外部システムとの連携の開放の条件
     * （{@code LegalEntityReadinessService}）が見る表を全て数える。表どうしの番号の不一致は、全ての組織へ同じ番号を割り当てる操作では
     * 「別の番号の記録」（{@link #countOtherLegalEntity}）と「番号の無い記録」のどちらかに必ず現れる。
     */
    @Select("""
            SELECT category, SUM(record_count) AS recordCount
            FROM (
              SELECT 'CUSTOMER' AS category, COUNT(*) AS record_count FROM m_customer
               WHERE deleted_flag = 0 AND legal_entity_id IS NULL
              UNION ALL SELECT 'ENGINEER', COUNT(*) FROM t_engineer WHERE deleted_flag = 0 AND legal_entity_id IS NULL
              UNION ALL SELECT 'PROJECT', COUNT(*) FROM t_project WHERE deleted_flag = 0 AND legal_entity_id IS NULL
              UNION ALL SELECT 'CONTRACT', COUNT(*) FROM t_contract WHERE deleted_flag = 0 AND legal_entity_id IS NULL
              UNION ALL SELECT 'INVOICE', COUNT(*) FROM t_invoice WHERE deleted_flag = 0 AND legal_entity_id IS NULL
              UNION ALL SELECT 'SALES', COUNT(*) FROM t_lead WHERE deleted_flag = 0 AND legal_entity_id IS NULL
              UNION ALL SELECT 'SALES', COUNT(*) FROM t_opportunity WHERE deleted_flag = 0 AND legal_entity_id IS NULL
              UNION ALL SELECT 'INTAKE', COUNT(*) FROM t_resume_ingestion
               WHERE deleted_flag = 0 AND legal_entity_id IS NULL
              UNION ALL SELECT 'INTAKE', COUNT(*) FROM t_project_ingestion
               WHERE deleted_flag = 0 AND legal_entity_id IS NULL
              UNION ALL SELECT 'INTAKE', COUNT(*) FROM t_bp_availability
               WHERE deleted_flag = 0 AND legal_entity_id IS NULL
              UNION ALL SELECT 'INTAKE', COUNT(*) FROM t_bp_availability_ingestion
               WHERE deleted_flag = 0 AND legal_entity_id IS NULL
            ) usages
            GROUP BY category
            HAVING SUM(record_count) > 0
            ORDER BY category
            """)
    List<LegalEntityUsageCount> countWithoutLegalEntity();

    /** 今の組織に付いている番号（昇順）。番号が1種類に決まっているかの判定に使う。 */
    @Select("SELECT DISTINCT legal_entity_id FROM m_organization_unit WHERE deleted_flag = 0 "
            + "AND legal_entity_id IS NOT NULL ORDER BY legal_entity_id")
    List<Long> selectOrganizationLegalEntityIds();

    /** 既に使われている法人の番号（組織・原価部門・顧客・要員）。入力欄の候補に使う。 */
    @Select("""
            SELECT legal_entity_id FROM m_organization_unit WHERE deleted_flag = 0 AND legal_entity_id IS NOT NULL
            UNION SELECT legal_entity_id FROM m_cost_center WHERE deleted_flag = 0 AND legal_entity_id IS NOT NULL
            UNION SELECT legal_entity_id FROM m_customer WHERE deleted_flag = 0 AND legal_entity_id IS NOT NULL
            UNION SELECT legal_entity_id FROM t_engineer WHERE deleted_flag = 0 AND legal_entity_id IS NOT NULL
            ORDER BY legal_entity_id
            LIMIT 100
            """)
    List<Long> selectUsedLegalEntityIds();
}
