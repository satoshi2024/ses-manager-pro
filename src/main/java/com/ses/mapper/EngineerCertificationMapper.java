package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.EngineerCertification;
import com.ses.service.certification.CertificationNumberRetentionCandidate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface EngineerCertificationMapper extends BaseMapper<EngineerCertification> {

    /**
     * スキルシートへ出す保有資格（#830）。有効なものだけ:
     * ACTIVE・現行（current_flag=1）・有効期限内（期限当日は有効）・
     * 資格マスタも有効。資格番号は出さないため取得しない。
     */
    @Select("SELECT m.display_name AS name, c.acquired_on AS acquired_on "
            + "FROM t_engineer_certification c "
            + "JOIN m_certification m ON m.id = c.certification_id "
            + "AND m.tenant_id = c.tenant_id AND m.deleted_flag = 0 AND m.active_flag = 1 "
            + "WHERE c.tenant_id = #{tenantId} AND c.engineer_id = #{engineerId} "
            + "AND c.deleted_flag = 0 AND c.record_state = 'ACTIVE' AND c.current_flag = 1 "
            + "AND (c.expires_on IS NULL OR c.expires_on >= #{today}) "
            + "ORDER BY c.acquired_on ASC, m.display_name ASC")
    List<com.ses.dto.skillsheet.SkillSheetCertificationDto> selectValidForSkillSheet(
            @Param("tenantId") String tenantId, @Param("engineerId") Long engineerId,
            @Param("today") java.time.LocalDate today);

    @Select("SELECT * FROM t_engineer_certification WHERE id = #{id} AND tenant_id = #{tenantId} "
            + "AND deleted_flag = 0")
    EngineerCertification selectByIdForTenant(@Param("id") Long id, @Param("tenantId") String tenantId);

    @Select("SELECT * FROM t_engineer_certification WHERE tenant_id = #{tenantId} "
            + "AND id = #{id} AND deleted_flag = 0 FOR UPDATE")
    EngineerCertification selectByTenantIdForUpdate(@Param("tenantId") String tenantId,
                                                    @Param("id") Long id);

    @Select("SELECT COUNT(*) FROM t_engineer_certification "
            + "WHERE tenant_id = #{tenantId} AND engineer_id = #{engineerId} "
            + "AND certification_id = #{certificationId} AND acquired_on = #{acquiredOn} "
            + "AND record_state IN ('DRAFT','SUBMITTED','VERIFIED','ACTIVE') "
            + "AND deleted_flag = 0 AND (#{excludeId} IS NULL OR id <> #{excludeId})")
    long countNonTerminalAcquisition(@Param("tenantId") String tenantId,
                                     @Param("engineerId") Long engineerId,
                                     @Param("certificationId") Long certificationId,
                                     @Param("acquiredOn") java.time.LocalDate acquiredOn,
                                     @Param("excludeId") Long excludeId);

    @Update("UPDATE t_engineer_certification SET record_state = #{recordState}, "
            + "current_flag = #{currentFlag}, current_holder_key = #{currentHolderKey}, "
            + "acquired_on = #{acquiredOn}, expires_on = #{expiresOn}, "
            + "expiry_rule_version = #{expiryRuleVersion}, revision = #{revision}, "
            + "updated_by = #{updatedBy}, version = version + 1 "
            + "WHERE id = #{id} AND tenant_id = #{tenantId} AND version = #{expectedVersion} "
            + "AND deleted_flag = 0")
    int updateLifecycleCas(@Param("id") Long id,
                           @Param("tenantId") String tenantId,
                           @Param("expectedVersion") Integer expectedVersion,
                           @Param("recordState") String recordState,
                           @Param("currentFlag") Integer currentFlag,
                           @Param("currentHolderKey") Long currentHolderKey,
                           @Param("acquiredOn") java.time.LocalDate acquiredOn,
                           @Param("expiresOn") java.time.LocalDate expiresOn,
                           @Param("expiryRuleVersion") Integer expiryRuleVersion,
                           @Param("revision") Integer revision,
                           @Param("updatedBy") Long updatedBy);

    @Update("UPDATE t_engineer_certification SET certificate_number_encrypted = #{encrypted}, "
            + "certificate_number_key_version = #{keyVersion}, "
            + "certificate_number_cipher_format = #{cipherFormat}, "
            + "certificate_number_masked = #{masked}, version = version + 1 "
            + "WHERE id = #{id} AND tenant_id = #{tenantId} AND version = #{expectedVersion} "
            + "AND deleted_flag = 0")
    int updateCertificateNumberForTenant(@Param("id") Long id, @Param("tenantId") String tenantId,
                                         @Param("expectedVersion") Integer expectedVersion,
                                         @Param("encrypted") byte[] encrypted,
                                         @Param("keyVersion") String keyVersion,
                                         @Param("cipherFormat") String cipherFormat,
                                         @Param("masked") String masked);

    /**
     * 資格番号の保存期限の候補（#698）。番号の4列のどれかが残っている行だけを返し、
     * 起算日の材料を添える。終端状態（CANCELLED・SUPERSEDED）になった日は event の
     * occurred_at（その状態になった最初の event）で、event が無い旧行は updated_at を使う
     * （終端化より前にはならないため、早く消す方向には倒れない）。退社は
     * t_engineer.resigned_at（#697）と、完了した退社案件の完了日の両方を返す
     * （resigned_at が無い既存の退社者も拾う。復職・再入社の完了が後にある退社は除く）。
     */
    @Select("SELECT c.id, c.tenant_id, c.engineer_id, c.record_state, c.expires_on, c.version, "
            + "CASE WHEN c.record_state IN ('CANCELLED', 'SUPERSEDED') THEN COALESCE("
            + "(SELECT MIN(DATE(e.occurred_at)) FROM t_certification_event e "
            + "WHERE e.tenant_id = c.tenant_id AND e.certification_record_id = c.id "
            + "AND e.effective_record_state IN ('CANCELLED', 'SUPERSEDED')), DATE(c.updated_at)) END AS terminal_on, "
            + "eng.resigned_at, "
            + "(SELECT MIN(DATE(lc.completed_at)) FROM t_lifecycle_case lc "
            + "WHERE lc.tenant_id = c.tenant_id AND lc.engineer_id = c.engineer_id "
            + "AND lc.lifecycle_type = 'RESIGNATION' AND lc.status = 'COMPLETED' AND lc.deleted_flag = 0 "
            + "AND lc.completed_at IS NOT NULL "
            + "AND NOT EXISTS (SELECT 1 FROM t_lifecycle_case r "
            + "WHERE r.tenant_id = lc.tenant_id AND r.engineer_id = lc.engineer_id "
            + "AND r.lifecycle_type IN ('REINSTATEMENT', 'JOIN') AND r.status = 'COMPLETED' "
            + "AND r.deleted_flag = 0 AND r.completed_at > lc.completed_at)) AS resignation_completed_on "
            + "FROM t_engineer_certification c "
            + "JOIN t_engineer eng ON eng.id = c.engineer_id AND eng.tenant_id = c.tenant_id "
            + "WHERE c.tenant_id = #{tenantId} AND c.deleted_flag = 0 "
            + "AND (c.certificate_number_encrypted IS NOT NULL "
            + "OR c.certificate_number_key_version IS NOT NULL "
            + "OR c.certificate_number_cipher_format IS NOT NULL "
            + "OR c.certificate_number_masked IS NOT NULL) "
            + "ORDER BY c.id")
    List<CertificationNumberRetentionCandidate> selectNumberRetentionCandidates(
            @Param("tenantId") String tenantId);

    /**
     * 保存期限を過ぎた資格番号の4列だけを消す（#698）。資格の記録の行・資格名・取得日・
     * 有効期限・event の履歴は残す。version の CAS で、候補抽出の後に番号が再登録された
     * 行は消さない。
     */
    @Update("UPDATE t_engineer_certification SET certificate_number_encrypted = NULL, "
            + "certificate_number_key_version = NULL, certificate_number_cipher_format = NULL, "
            + "certificate_number_masked = NULL, version = version + 1, updated_at = CURRENT_TIMESTAMP "
            + "WHERE id = #{id} AND tenant_id = #{tenantId} AND version = #{expectedVersion} "
            + "AND deleted_flag = 0 "
            + "AND (certificate_number_encrypted IS NOT NULL "
            + "OR certificate_number_key_version IS NOT NULL "
            + "OR certificate_number_cipher_format IS NOT NULL "
            + "OR certificate_number_masked IS NOT NULL)")
    int purgeCertificateNumber(@Param("id") Long id, @Param("tenantId") String tenantId,
                               @Param("expectedVersion") Integer expectedVersion);
}
