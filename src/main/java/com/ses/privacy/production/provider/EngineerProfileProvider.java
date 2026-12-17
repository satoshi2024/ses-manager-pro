package com.ses.privacy.production.provider;

import com.ses.privacy.production.retention.catalog.SubjectAttribution;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 要員の基本情報と顔写真（{@code t_engineer}、pii-inventory.md DB-004）と資格番号
 * （{@code t_engineer_certification} の番号4列、DB-160。#698）。
 *
 * <p>本人の導出: {@code ENGINEER ← t_engineer.id}、資格番号は
 * {@code ENGINEER ← t_engineer_certification.engineer_id}。顔写真の保存名は {@code photo_url}
 * （{@code EngineerFileReferenceProvider}・{@code FileScopeValidationService} と同じ列）。
 * 単価・原価・組織の内部ID・作成者・version 列は読まない。資格番号の暗号文・鍵 version・
 * 形式・mask も読まない（番号が残っている行の有無だけを WHERE で判定し、返す列は
 * 行の識別と状態だけにする）。
 */
@Component
public class EngineerProfileProvider implements ProductionPrivacyProvider {

    public static final String PROVIDER_ID = "engineer-profile";
    public static final String PROFILE = "ENGINEER_PROFILE";
    public static final String PHOTO = "ENGINEER_PHOTO";
    public static final String CERTIFICATION_PII = "CERTIFICATION_PII";

    static final ProviderTable ENGINEER = new ProviderTable("t_engineer", List.of(
            "id", "tenant_id", "full_name", "full_name_kana", "initial_name", "gender", "birth_date", "nationality",
            "nearest_station", "prefecture", "railway_company", "phone", "employment_type", "status",
            "available_date", "experience_years", "japanese_level", "resume_summary", "photo_url", "remarks",
            "created_at", "updated_at", "deleted_flag"), List.of("photo_url"));

    /** 資格番号の行。番号4列は allow-list に入れず、残っている行だけを WHERE で絞る。 */
    static final ProviderTable CERTIFICATION = new ProviderTable("t_engineer_certification", List.of(
            "id", "tenant_id", "engineer_id", "record_state", "deleted_flag"), List.of());

    private static final List<SubjectLink> LINKS = List.of(new SubjectLink(PrivacySubjectType.ENGINEER, "t_engineer.id"));
    private static final List<SubjectLink> CERTIFICATION_LINKS = List.of(
            new SubjectLink(PrivacySubjectType.ENGINEER, "t_engineer_certification.engineer_id"));

    private final PrivacyReadOnlyQuery query;

    public EngineerProfileProvider(PrivacyReadOnlyQuery query) {
        this.query = query;
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public List<ProviderDataElement> dataElements() {
        return List.of(ProviderDataElement.exact(PROFILE, SubjectAttribution.ATTRIBUTABLE, LINKS),
                ProviderDataElement.exact(PHOTO, SubjectAttribution.ATTRIBUTABLE, LINKS),
                ProviderDataElement.exact(CERTIFICATION_PII, SubjectAttribution.ATTRIBUTABLE, CERTIFICATION_LINKS));
    }

    @Override
    public List<ProviderTable> tables() {
        return List.of(ENGINEER, CERTIFICATION);
    }

    @Override
    public List<PrivacyRecord> findBySubject(String tenantId, PrivacySubjectRef subject) {
        ProviderRows.requireTenant(tenantId);
        if (subject.type() != PrivacySubjectType.ENGINEER) {
            return List.of();
        }
        List<PrivacyRecord> records = new ArrayList<>();
        for (Map<String, Object> row : query.select(ENGINEER, "tenant_id = :tenantId AND id = :subjectId",
                ProviderRows.params(tenantId, subject))) {
            List<String> elements = ProviderRows.text(row.get("photo_url")) == null
                    ? List.of(PROFILE) : List.of(PROFILE, PHOTO);
            records.add(ProviderRows.toRecord(PROVIDER_ID, ENGINEER, row, elements, true));
        }
        for (Map<String, Object> row : query.select(CERTIFICATION,
                "tenant_id = :tenantId AND engineer_id = :subjectId "
                        + "AND (certificate_number_encrypted IS NOT NULL "
                        + "OR certificate_number_key_version IS NOT NULL "
                        + "OR certificate_number_cipher_format IS NOT NULL "
                        + "OR certificate_number_masked IS NOT NULL)",
                ProviderRows.params(tenantId, subject))) {
            records.add(ProviderRows.toRecord(PROVIDER_ID, CERTIFICATION, row,
                    List.of(CERTIFICATION_PII), false));
        }
        return records;
    }
}
