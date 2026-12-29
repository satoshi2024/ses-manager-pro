package com.ses.migrator;

import com.ses.privacy.production.retention.hold.PrivacyHoldFileReferenceProvider;
import com.ses.service.FileReferenceProvider;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.impl.ServiceRequestFileReferenceProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code uploads verify} の SQL が、app の孤児の清掃が守る集合（{@code FileReferenceProvider} の全て）と同じであること。provider を足した・条件を
 * 変えた時に、SQL の直し忘れを止める。全ての表に、守られる行と守られない行を入れて比べる（class の transaction で rollback）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class UploadReferencesTest {

    private static final long BASE = 934_000_000L;
    private static final String TENANT = "default";
    /** 別の DB（保全の記録）を要る provider。行が論理削除された file を守るので、{@link UploadReferences#known} で「行はある」に分類する。 */
    private static final Class<?> HOLD = PrivacyHoldFileReferenceProvider.class;

    @Autowired
    private List<FileReferenceProvider> providers;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void SQLの集合は全てのproviderの集合と同じである() {
        Set<String> expected = insert();

        // app の清掃と同じく、tenant の context の中で集める
        Set<String> provided = new TreeSet<>();
        AccountingTenantContextHolder.runWithTenant(TENANT, () -> {
            for (FileReferenceProvider provider : providers) {
                if (!HOLD.isInstance(provider)) {
                    provided.addAll(provider.referencedFileNames());
                }
            }
        });
        Set<String> read = new TreeSet<>();
        Set<String> known = new HashSet<>();
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            UploadReferences references = new UploadReferences(connection);
            try {
                for (UploadReferences.Kind kind : UploadReferences.Kind.values()) {
                    if (kind.protectedByCleanup()) {
                        references.live(kind, reference -> {
                            read.add(reference.name().strip());
                            if (kind.documentKey()) {
                                read.add(reference.name().substring(reference.name().lastIndexOf('/') + 1));
                            }
                        });
                        references.known(kind, reference -> known.add(reference.name().strip()));
                    }
                }
            } catch (MigratorException impossible) {
                throw new IllegalStateException(impossible);
            }
            return null;
        });
        provided.remove("");
        read.remove("");

        assertThat(provided).as("試験の行が全ての provider に届いている（比べる物が空でない）").containsAll(expected);
        assertThat(read).isEqualTo(provided);
        assertThat(known).as("論理削除された行の名前も「行はある」に数える").contains("p34-photo-deleted.png", "p34-meta-deleted.pdf",
                "p34/doc-deleted", "p34-resume-rejected.pdf", "p34-resume-deleted.pdf", "p34-project-deleted.eml", "p34-bp-deleted.eml",
                "p34-sheet-deleted.pdf",
                "p34/agreement-deleted", "p34/wage-check-deleted", "p34/client-info-deleted", "p34/material-deleted");
    }

    /** provider が増えた時に、この一覧と SQL を見直させる。 */
    @Test
    void providerの一覧は確かめた物と同じである() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AssignableTypeFilter(FileReferenceProvider.class));
        Set<String> names = scanner.findCandidateComponents("com.ses").stream()
                .map(candidate -> candidate.getBeanClassName().substring(candidate.getBeanClassName().lastIndexOf('.') + 1))
                .filter(name -> !name.contains("Test")).collect(Collectors.toCollection(TreeSet::new));
        assertThat(names).as("FileReferenceProvider を足したら、UploadReferences.Kind と、この試験の行を足してください").containsExactly(
                "BpAvailabilityFileReferenceProvider", "DocumentArchiveFileReferenceProvider", "EngineerFileReferenceProvider",
                "FileSecurityMetadataReferenceProvider", "GlEvidenceFileReferenceProvider",
                "PrivacyExportPackageFileReferenceProvider",
                HOLD.getSimpleName(), "ProjectIngestionFileReferenceProvider", "ProposalFileReferenceProvider",
                "ResumeIngestionFileReferenceProvider", ServiceRequestFileReferenceProvider.class.getSimpleName(),
                "TreatmentFileReferenceProvider");
    }

    private Set<String> insert() {
        // 要員の写真・提案の skill sheet
        for (int index = 0; index < 2; index++) {
            jdbc.update("INSERT INTO t_engineer (id, tenant_id, full_name, employment_type, photo_url, deleted_flag) VALUES (?, ?, 'P34 要員', '正社員', ?, ?)",
                    BASE + index, TENANT, index == 0 ? "p34-photo.png" : "p34-photo-deleted.png", index);
        }
        jdbc.update("INSERT INTO m_customer (id, company_name) VALUES (?, 'P34 顧客')", BASE);
        jdbc.update("INSERT INTO t_project (id, project_name, customer_id) VALUES (?, 'P34 案件', ?)", BASE, BASE);
        for (int index = 0; index < 2; index++) {
            jdbc.update("INSERT INTO t_proposal (id, engineer_id, project_id, status, skill_sheet_path, deleted_flag) VALUES (?, ?, ?, '書類選考中', ?, ?)",
                    BASE + index, BASE, BASE, index == 0 ? "p34-sheet.pdf" : "p34-sheet-deleted.pdf", index);
        }
        // 取込
        for (String[] row : new String[][]{{"0", "EML", "p34-project.eml", "0"}, {"1", "EML", "p34-project-deleted.eml", "1"}, {"2", "TEXT", "p34-project-paste", "0"}}) {
            jdbc.update("INSERT INTO t_project_ingestion (id, tenant_id, source_type, stored_file_name, status, deleted_flag) VALUES (?, ?, ?, ?, '要確認', ?)",
                    BASE + Long.parseLong(row[0]), TENANT, row[1], row[2], Integer.parseInt(row[3]));
        }
        for (String[] row : new String[][]{{"0", "p34-resume.pdf", "確定済", "0"}, {"1", "p34-resume-rejected.pdf", "却下", "0"},
                {"2", "p34-resume-deleted.pdf", "確定済", "1"}}) {
            jdbc.update("INSERT INTO t_resume_ingestion (id, tenant_id, original_file_name, stored_file_name, file_ext, status, deleted_flag) "
                            + "VALUES (?, ?, 'resume.pdf', ?, 'pdf', ?, ?)", BASE + Long.parseLong(row[0]), TENANT, row[1], row[2], Integer.parseInt(row[3]));
        }
        for (String[] row : new String[][]{{"0", "p34-bp.eml", "eml", "0"}, {"1", "p34-bp-deleted.eml", "eml", "1"}, {"2", "p34-bp-paste", "PASTE", "0"}}) {
            jdbc.update("INSERT INTO t_bp_availability_ingestion (id, original_file_name, stored_file_name, file_ext, status, deleted_flag) "
                            + "VALUES (?, 'bp.eml', ?, ?, '確定済', ?)", BASE + Long.parseLong(row[0]), row[1], row[2], Integer.parseInt(row[3]));
        }
        // 隔離・公開の記録
        for (String[] row : new String[][]{{"0", "p34-meta.pdf", "PUBLISHED", "0"}, {"1", "p34-meta-deleted.pdf", "PUBLISHED", "1"},
                {"2", "p34-meta-quarantined.pdf", "QUARANTINED", "0"}, {"3", "contracts/34/p34.pdf", "PUBLISHED", "0"}}) {
            jdbc.update("INSERT INTO t_file_security_metadata (id, tenant_id, stored_name, file_kind, storage_state, scan_status, deleted_flag) "
                            + "VALUES (?, ?, ?, 'SKILL_SHEET', ?, 'CLEAN', ?)", BASE + Long.parseLong(row[0]), TENANT, row[1], row[2], Integer.parseInt(row[3]));
        }
        // 文書の版
        jdbc.update("INSERT INTO t_document (id, tenant_id, document_type, title, direction, amount, deleted_flag) VALUES (?, ?, 'CONTRACT', 'doc', 'IN', 1, 0)",
                BASE, TENANT);
        for (int index = 0; index < 2; index++) {
            jdbc.update("INSERT INTO t_document_version (id, tenant_id, document_id, version_no, storage_key, original_name, sha256, source_type, "
                            + "business_key, version_discriminator, deleted_flag) VALUES (?, ?, ?, ?, ?, 'original.pdf', ?, 'P34_TEST', ?, 'v', ?)",
                    BASE + index, TENANT, BASE, index + 1, index == 0 ? "p34/doc-live" : "p34/doc-deleted", "a".repeat(64), "p34:" + index, index);
        }
        // DSAR の開示 package
        jdbc.update("INSERT INTO t_privacy_request (id, tenant_id, request_no, request_type, status, channel, received_at, intake_ticket_ref, identity_state, "
                + "prepared_by, row_version, created_by, created_at, updated_at) VALUES (?, ?, 'P34-DSAR', 'ACCESS', 'PREVIEWED', 'EMAIL', "
                + "TIMESTAMP '2026-11-01 00:00:00', 'T-P34', 'VERIFIED', 1, 5, 1, TIMESTAMP '2026-11-01 00:00:00', TIMESTAMP '2026-11-01 00:00:00')", BASE, TENANT);
        for (String[] row : new String[][]{{"0", "p34-package.json", "DRAFT", null}, {"1", "p34-package-purged.json", "PURGED", "2026-11-02 00:00:00"}}) {
            jdbc.update("INSERT INTO t_privacy_export_package (id, tenant_id, request_id, stored_name, content_sha256, size_bytes, status, purge_after, "
                            + "purged_at, created_by, created_at) VALUES (?, ?, ?, ?, ?, 10, ?, TIMESTAMP '2026-12-01 00:00:00', ?, 1, TIMESTAMP '2026-11-01 00:00:00')",
                    BASE + Long.parseLong(row[0]), TENANT, BASE, row[1], "c".repeat(64), row[2], row[3]);
        }
        // 待遇の台帳（労使協定書・派遣先待遇情報・待遇説明資料）
        for (int index = 0; index < 2; index++) {
            String suffix = index == 0 ? "-live" : "-deleted";
            jdbc.update("INSERT INTO m_labor_agreement (id, tenant_id, valid_from, valid_to, counterparty_type, agreement_file_name, deleted_flag) "
                            + "VALUES (?, ?, DATE '2026-04-01', DATE '2027-03-31', 'MAJORITY_UNION', ?, ?)",
                    BASE + index, TENANT, "p34/agreement" + suffix, index);
            jdbc.update("INSERT INTO t_labor_agreement_wage_check (id, tenant_id, labor_agreement_id, fiscal_year, confirmed_date, result, file_name, deleted_flag) "
                            + "VALUES (?, ?, ?, 2027, DATE '2027-03-01', 'EQUAL_OR_ABOVE', ?, ?)",
                    BASE + index, TENANT, BASE + index, "p34/wage-check" + suffix, index);
            jdbc.update("INSERT INTO t_client_treatment_info (id, tenant_id, contract_id, treatment_scheme, received_date, file_name, deleted_flag) "
                            + "VALUES (?, ?, ?, 'CLIENT_EQUAL_BALANCED', DATE '2026-04-01', ?, ?)",
                    BASE + index, TENANT, BASE, "p34/client-info" + suffix, index);
            jdbc.update("INSERT INTO t_treatment_explanation_history (id, tenant_id, engineer_id, requested_date, material_file_name, deleted_flag) "
                    + "VALUES (?, ?, ?, DATE '2026-04-01', ?, ?)", BASE + index, TENANT, BASE, "p34/material" + suffix, index);
        }
        // 会計仕訳の証憑添付（#1567）
        jdbc.update("INSERT INTO t_gl_entry_attachment (id, tenant_id, legal_entity_id, stored_name, original_name, file_size) "
                + "VALUES (?, ?, 1, 'p34-gl-evidence.pdf', 'receipt.pdf', 123)", BASE, TENANT);
        // 銀行明細CSVの元file（#1573）
        jdbc.update("INSERT INTO t_bank_statement_import (id, tenant_id, legal_entity_id, bank_account_id, format_code, "
                + "file_name, file_sha256, stored_name, file_size, period_from, period_to, opening_balance, closing_balance, "
                + "line_count, imported_line_count, duplicate_line_count, imported_at) "
                + "VALUES (?, ?, 1, 1, 'TRUNK_WEB_PASSBOOK_CSV', 'bank.csv', ?, 'p34-bank-import.csv', 456, "
                + "DATE '2026-09-01', DATE '2026-09-30', 0, 0, 0, 0, 0, TIMESTAMP '2026-10-01 00:00:00')",
                BASE, TENANT, "b".repeat(64));
        return Set.of("p34/agreement-live", "agreement-live", "p34/wage-check-live", "wage-check-live", "p34/client-info-live", "client-info-live", "p34/material-live", "material-live",
                "p34-photo.png", "p34-sheet.pdf", "p34-project.eml", "p34-resume.pdf", "p34-bp.eml", "p34-meta.pdf", "p34-meta-quarantined.pdf",
                "contracts/34/p34.pdf", "p34/doc-live", "doc-live", "p34-package.json", "p34-gl-evidence.pdf",
                "p34-bank-import.csv");
    }
}
