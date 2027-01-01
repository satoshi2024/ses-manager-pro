package com.ses.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;

/** 初期設定のチェックリスト（#1602）の件数だけを数える。明細や個人の情報は返さない。 */
@Mapper
public interface SetupChecklistMapper {

    /** 今日有効な組織の数。 */
    @Select("""
            SELECT COUNT(*) FROM m_organization_unit ou
            WHERE ou.deleted_flag = 0 AND ou.valid_from <= #{today}
              AND (ou.valid_to IS NULL OR ou.valid_to >= #{today})
            """)
    long countOrganizations(@Param("today") LocalDate today);

    /** 今日有効な組織のうち、法人が割り当てられていない数。 */
    @Select("""
            SELECT COUNT(*) FROM m_organization_unit ou
            WHERE ou.deleted_flag = 0 AND ou.valid_from <= #{today}
              AND (ou.valid_to IS NULL OR ou.valid_to >= #{today})
              AND ou.legal_entity_id IS NULL
            """)
    long countOrganizationsWithoutLegalEntity(@Param("today") LocalDate today);

    /** 有効な営業・HR・マネージャーのうち、今日有効な組織への所属が無い数（#1589 と同じ条件）。 */
    @Select("""
            SELECT COUNT(*) FROM sys_user u
            WHERE u.deleted_flag = 0 AND u.status = 1 AND u.tenant_id = #{tenantId}
              AND u.role IN ('営業', 'HR', 'マネージャー')
              AND NOT EXISTS (
                SELECT 1 FROM t_user_organization uo
                JOIN m_organization_unit ou ON ou.id = uo.organization_id AND ou.deleted_flag = 0
                     AND ou.valid_from <= #{today} AND (ou.valid_to IS NULL OR ou.valid_to >= #{today})
                WHERE uo.user_id = u.id AND uo.deleted_flag = 0
                  AND uo.valid_from <= #{today} AND (uo.valid_to IS NULL OR uo.valid_to >= #{today}))
            """)
    long countStaffWithoutOrganization(@Param("tenantId") String tenantId, @Param("today") LocalDate today);

    /** 有効な要員アカウントのうち、要員に紐付いていない数（#1601）。 */
    @Select("""
            SELECT COUNT(*) FROM sys_user u
            WHERE u.deleted_flag = 0 AND u.status = 1 AND u.tenant_id = #{tenantId} AND u.role = '要員'
              AND NOT EXISTS (SELECT 1 FROM t_engineer_account_link l WHERE l.sys_user_id = u.id)
            """)
    long countUnlinkedEmployeeAccounts(@Param("tenantId") String tenantId);

    /**
     * 今日有効な組織のうち、勤怠・休暇に使える休日の表（その組織か、その法人の範囲）が無い数。
     * 全社の表は勤怠に使われないため、あっても足りないものとして数える。
     */
    @Select("""
            SELECT COUNT(*) FROM m_organization_unit ou
            WHERE ou.deleted_flag = 0 AND ou.valid_from <= #{today}
              AND (ou.valid_to IS NULL OR ou.valid_to >= #{today})
              AND NOT EXISTS (
                SELECT 1 FROM m_work_calendar c
                WHERE c.deleted_flag = 0 AND c.status IN ('有効', 'ACTIVE') AND c.valid_from <= #{today}
                  AND (c.valid_to IS NULL OR c.valid_to >= #{today}) AND c.engineer_id IS NULL
                  AND (c.organization_id = ou.id
                       OR (c.organization_id IS NULL AND c.legal_entity_id = ou.legal_entity_id)))
            """)
    long countOrganizationsWithoutCalendar(@Param("today") LocalDate today);

    /** 今日有効な承認ルートの数（申請種別ごと）。 */
    @Select("""
            SELECT COUNT(*) FROM m_approval_route r
            WHERE r.deleted_flag = 0 AND r.active_flag = 1 AND r.tenant_id = #{tenantId}
              AND r.request_type = #{requestType} AND r.valid_from <= #{today}
              AND (r.valid_to IS NULL OR r.valid_to >= #{today})
            """)
    long countApprovalRoutes(@Param("tenantId") String tenantId, @Param("requestType") String requestType,
                             @Param("today") LocalDate today);

    /** 今日有効なライフサイクルのテンプレートの数（手続の種別ごと）。 */
    @Select("""
            SELECT COUNT(*) FROM m_lifecycle_template t
            WHERE t.deleted_flag = 0 AND t.status = 'ACTIVE' AND t.template_type = #{templateType}
              AND t.valid_from <= #{today} AND (t.valid_to IS NULL OR t.valid_to >= #{today})
            """)
    long countLifecycleTemplates(@Param("templateType") String templateType, @Param("today") LocalDate today);

    /** アカウントに紐付いた要員のうち、有給の付与が一度も無い数。 */
    @Select("""
            SELECT COUNT(*) FROM t_engineer_account_link l
            JOIN sys_user u ON u.id = l.sys_user_id AND u.deleted_flag = 0 AND u.status = 1
                 AND u.tenant_id = #{tenantId}
            WHERE NOT EXISTS (SELECT 1 FROM t_leave_ledger g
                  WHERE g.engineer_id = l.engineer_id AND g.deleted_flag = 0
                    AND g.leave_type = '有給' AND g.ledger_type = 'GRANT')
            """)
    long countEmployeesWithoutPaidLeave(@Param("tenantId") String tenantId);

    /** 給与（freee人事労務）の接続の数。 */
    @Select("SELECT COUNT(*) FROM t_freee_connection WHERE deleted_flag = 0")
    long countPayrollConnections();

    /** 今日有効な組織に割り当てられている法人の数。 */
    @Select("""
            SELECT COUNT(DISTINCT ou.legal_entity_id) FROM m_organization_unit ou
            WHERE ou.deleted_flag = 0 AND ou.legal_entity_id IS NOT NULL AND ou.valid_from <= #{today}
              AND (ou.valid_to IS NULL OR ou.valid_to >= #{today})
            """)
    long countLegalEntities(@Param("today") LocalDate today);

    /** そのうち、今日有効な発行法人プロフィール（名称・住所・電話）がそろっていない法人の数。 */
    @Select("""
            SELECT COUNT(DISTINCT ou.legal_entity_id) FROM m_organization_unit ou
            WHERE ou.deleted_flag = 0 AND ou.legal_entity_id IS NOT NULL AND ou.valid_from <= #{today}
              AND (ou.valid_to IS NULL OR ou.valid_to >= #{today})
              AND NOT EXISTS (SELECT 1 FROM t_issuer_profile p
                  WHERE p.legal_entity_id = ou.legal_entity_id AND p.deleted_flag = 0
                    AND (p.effective_from IS NULL OR p.effective_from <= #{today})
                    AND (p.effective_to IS NULL OR p.effective_to >= #{today})
                    AND TRIM(COALESCE(p.address_line1, '')) <> '' AND TRIM(COALESCE(p.phone, '')) <> '')
            """)
    long countLegalEntitiesWithoutIssuerProfile(@Param("today") LocalDate today);

    /** そのうち、適格請求書の登録番号が入っていない法人の数。 */
    @Select("""
            SELECT COUNT(DISTINCT ou.legal_entity_id) FROM m_organization_unit ou
            WHERE ou.deleted_flag = 0 AND ou.legal_entity_id IS NOT NULL AND ou.valid_from <= #{today}
              AND (ou.valid_to IS NULL OR ou.valid_to >= #{today})
              AND NOT EXISTS (SELECT 1 FROM t_issuer_profile p
                  WHERE p.legal_entity_id = ou.legal_entity_id AND p.deleted_flag = 0
                    AND (p.effective_from IS NULL OR p.effective_from <= #{today})
                    AND (p.effective_to IS NULL OR p.effective_to >= #{today})
                    AND TRIM(COALESCE(p.registration_number, '')) <> '')
            """)
    long countLegalEntitiesWithoutRegistrationNumber(@Param("today") LocalDate today);

    /** そのうち、振込先の口座が無い法人の数。 */
    @Select("""
            SELECT COUNT(DISTINCT ou.legal_entity_id) FROM m_organization_unit ou
            WHERE ou.deleted_flag = 0 AND ou.legal_entity_id IS NOT NULL AND ou.valid_from <= #{today}
              AND (ou.valid_to IS NULL OR ou.valid_to >= #{today})
              AND NOT EXISTS (SELECT 1 FROM t_issuer_bank_account b
                  WHERE b.legal_entity_id = ou.legal_entity_id AND b.deleted_flag = 0)
            """)
    long countLegalEntitiesWithoutBankAccount(@Param("today") LocalDate today);
}
