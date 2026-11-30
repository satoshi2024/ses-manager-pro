package com.ses.importcenter.metadata;

import com.ses.common.exception.BusinessException;
import com.ses.importcenter.foundation.ImportEncoding;
import com.ses.importcenter.foundation.ImportEntity;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.state.FeatureEnablementOverlay;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.service.AuditLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Q-5・ENT-FE-C2: 本番admission portは既定deny、取込元の許可の名単が有効で source が含まれる場合だけ許可し、判定を監査へ残す。名単は要求
 * ごとに読み、BEFORE_BODY と CONTENT の間に名単が変われば拒否する（token は名単の指紋に束縛される）。
 */
class ImportAdmissionPortTest {
    private static final ImportAuthorizedContext CONTEXT = new ImportAuthorizedContext("tenant-a", 1, 2);
    private static final ImportUploadSource SOURCE = new ImportUploadSource(3, "legacy-crm", 1);
    private static final String SHA = "a".repeat(64);

    private AuditLogService audit;

    @BeforeEach
    void prepareAudit() {
        audit = mock(AuditLogService.class);
    }

    @Test
    void 名単が無ければbodyの前に拒否して監査へ残す() {
        ImportAdmissionPort admission = new ApprovedSourceImportAdmissionPort(source(List.of()), audit);

        BusinessException failure = assertThrows(BusinessException.class, () -> admission.admitBeforeBody(
                CONTEXT, SOURCE, ImportEntity.CUSTOMER, "ses-import-v1", ImportEncoding.UTF8));

        assertEquals(403, failure.getCode());
        assertEquals("error.import.sourceNotApproved", failure.getMessageKey());
        ArgumentCaptor<String> uri = ArgumentCaptor.forClass(String.class);
        verify(audit).record(any(), eq("ADMISSION"), uri.capture(), eq(403), eq("IMPORT_ADMISSION_DENIED"), eq(false));
        assertTrue(uri.getValue().contains("result=DENIED"));
        assertTrue(uri.getValue().contains("sources=-"));
        assertTrue(uri.getValue().contains("reason=setting.sourceCodes.missing"));
        verify(audit, never()).recordRequired(any(), anyString(), anyString(), anyInt(), anyString(), anyBoolean());
        assertThrows(BusinessException.class, () -> admission.admitContent(null, SHA));
    }

    @Test
    void 名単にあるsourceを許可し両段の必須の監査に指紋の先頭だけを残す() {
        ImportAdmissionPort admission = new ApprovedSourceImportAdmissionPort(source(List.of("legacy-crm")), audit);

        ImportAdmissionToken token = admission.admitBeforeBody(CONTEXT, new ImportUploadSource(3, "LEGACY-CRM", 1),
                ImportEntity.CUSTOMER, "ses-import-v1", ImportEncoding.SHIFT_JIS);
        ImportAdmissionManifest manifest = admission.admitContent(token, SHA);

        assertEquals("tenant-a", token.tenantId());
        assertEquals(3, token.sourceSystemId());
        assertTrue(token.fixtureKey().startsWith("nf06-admission:ba06505e0869de7e:"), token.fixtureKey());
        assertEquals("A1A_CONTENT", manifest.phase());
        assertEquals(SHA, manifest.sourceSha256());
        assertEquals(ImportEncoding.SHIFT_JIS, manifest.encoding());
        assertNull(manifest.documentId());
        ArgumentCaptor<String> uris = ArgumentCaptor.forClass(String.class);
        verify(audit, org.mockito.Mockito.times(2)).recordRequired(any(), eq("ADMISSION"), uris.capture(), eq(200),
                eq("IMPORT_ADMISSION_ALLOWED"), eq(true));
        List<String> recorded = uris.getAllValues();
        assertTrue(recorded.get(0).contains("phase=BEFORE_BODY") && recorded.get(0).contains(";sources=ba06505e0869de7e")
                && recorded.get(0).contains("source=legacy-crm"), recorded.get(0));
        assertTrue(recorded.get(1).contains("phase=CONTENT") && recorded.get(1).contains("sha=" + SHA.substring(0, 12)));
        assertFalse(recorded.get(1).contains(SHA), "hash全体は監査へ書かない");
    }

    @Test
    void 名単に無いsourceとtenantの違いと対象外のentityとschemaを拒否する() {
        ImportAdmissionPort admission = new ApprovedSourceImportAdmissionPort(source(List.of("legacy-crm")), audit);

        assertDenied(() -> admission.admitBeforeBody(CONTEXT, new ImportUploadSource(4, "other-source", 1),
                ImportEntity.CUSTOMER, "ses-import-v1", ImportEncoding.UTF8));
        assertDenied(() -> admission.admitBeforeBody(new ImportAuthorizedContext("tenant-b", 1, 2), SOURCE,
                ImportEntity.CUSTOMER, "ses-import-v1", ImportEncoding.UTF8));
        assertDenied(() -> admission.admitBeforeBody(CONTEXT, SOURCE, ImportEntity.ENGINEER, "ses-import-v1",
                ImportEncoding.UTF8));
        assertDenied(() -> admission.admitBeforeBody(CONTEXT, SOURCE, ImportEntity.CUSTOMER, "ses-import-v2",
                ImportEncoding.UTF8));
        verify(audit, never()).recordRequired(any(), anyString(), anyString(), anyInt(), anyString(), anyBoolean());
    }

    @Test
    void 正しくない名単では拒否する() {
        for (List<String> codes : List.of(List.of("legacy-crm", "9starts-with-digit"), List.of("legacy crm"),
                java.util.stream.IntStream.rangeClosed(1, 51).mapToObj(i -> "legacy-crm" + i).toList())) {
            assertDenied(() -> new ApprovedSourceImportAdmissionPort(source(codes), audit).admitBeforeBody(
                    CONTEXT, SOURCE, ImportEntity.CUSTOMER, "ses-import-v1", ImportEncoding.UTF8));
        }
        assertDenied(() -> new ApprovedSourceImportAdmissionPort(new ImportAdmissionSettingSource.Property(
                properties(List.of("legacy-crm")), FeatureEnablementTenant.fixed("tenant a")), audit).admitBeforeBody(
                CONTEXT, SOURCE, ImportEntity.CUSTOMER, "ses-import-v1", ImportEncoding.UTF8));
    }

    /** BEFORE_BODY と CONTENT の間に名単が変わったら、足しただけでも 403（token は発行時の名単の指紋に束縛される）。 */
    @Test
    void 二段の間に名単が変わったtokenと偽造したtokenを拒否する() {
        FeatureEnablementSnapshotHolder holder = holder("legacy-crm");
        ImportAdmissionPort admission = new ApprovedSourceImportAdmissionPort(
                new ImportAdmissionSettingSource.Database(holder, FeatureEnablementTenant.fixed("tenant-a")), audit);
        ImportAdmissionToken token = admission.admitBeforeBody(CONTEXT, SOURCE, ImportEntity.CUSTOMER,
                "ses-import-v1", ImportEncoding.UTF8);
        assertNotNull(admission.admitContent(token, SHA));

        for (String changed : new String[]{"added-later,legacy-crm", "other-source", null}) {
            holder.replace(snapshot(changed));
            assertDenied(() -> admission.admitContent(token, SHA));
        }
        holder.replace(snapshot("LEGACY-CRM"));
        assertNotNull(admission.admitContent(token, SHA), "大文字小文字の違いだけなら同じ名単");

        ImportAdmissionToken forged = new ImportAdmissionToken(token.tenantId(), token.actorUserId(),
                token.legalEntityId(), token.sourceSystemId(), token.sourceVersion(), token.entity(),
                token.schemaVersion(), token.encoding(), "nf06-admission:0000000000000000:x");
        assertDenied(() -> admission.admitContent(forged, SHA));
        ImportAdmissionToken legacy = new ImportAdmissionToken(token.tenantId(), token.actorUserId(),
                token.legalEntityId(), token.sourceSystemId(), token.sourceVersion(), token.entity(),
                token.schemaVersion(), token.encoding(), "nf06-approval:DO-NF06-2026-001:0000000000000000:x");
        assertDenied(() -> admission.admitContent(legacy, SHA));
    }

    @Test
    void 必須の監査を書けなければ許可しない() {
        doThrow(new IllegalStateException("audit down")).when(audit)
                .recordRequired(any(), anyString(), anyString(), anyInt(), anyString(), anyBoolean());
        ImportAdmissionPort admission = new ApprovedSourceImportAdmissionPort(source(List.of("legacy-crm")), audit);

        BusinessException failure = assertThrows(BusinessException.class, () -> admission.admitBeforeBody(
                CONTEXT, SOURCE, ImportEntity.CUSTOMER, "ses-import-v1", ImportEncoding.UTF8));
        assertEquals(503, failure.getCode());
        assertEquals("error.import.auditUnavailable", failure.getMessageKey());

        BusinessException noAudit = assertThrows(BusinessException.class, () -> new ApprovedSourceImportAdmissionPort(
                source(List.of("legacy-crm")), (AuditLogService) null).admitBeforeBody(CONTEXT, SOURCE, ImportEntity.CUSTOMER, "ses-import-v1",
                ImportEncoding.UTF8));
        assertEquals(503, noAudit.getCode());
    }

    @Test
    void 名単の評価は1件から50件までで形式外と空を区別する() {
        assertEquals(List.of("sourceCodes.missing"), ImportAdmissionPolicy.evaluate("default", List.of(" ", "")).violations());
        assertEquals(List.of("sourceCodes.missing"), ImportAdmissionPolicy.evaluate("default", null).violations());
        assertEquals(List.of("sourceCodes.format"), ImportAdmissionPolicy.evaluate("default", List.of("a", "-b")).violations());
        assertEquals(List.of("sourceCodes.format"),
                ImportAdmissionPolicy.evaluate("default", List.of("a" + "b".repeat(64))).violations(), "65文字");
        List<String> fifty = java.util.stream.IntStream.rangeClosed(1, 50).mapToObj(i -> "src-" + i).toList();
        assertTrue(ImportAdmissionPolicy.evaluate("default", fifty).complete());
        List<String> fiftyOne = java.util.stream.IntStream.rangeClosed(1, 51).mapToObj(i -> "src-" + i).toList();
        assertEquals(List.of("sourceCodes.tooMany"), ImportAdmissionPolicy.evaluate("default", fiftyOne).violations());
        assertEquals(List.of("tenantId.format"), ImportAdmissionPolicy.evaluate("a\nb", List.of("crm")).violations());

        ImportAdmissionPolicy.Evaluation complete = ImportAdmissionPolicy.evaluate("default", List.of("Legacy-CRM"));
        assertNotNull(complete.snapshot());
        assertTrue(complete.snapshot().approvesSourceCode("legacy-crm"));
        assertFalse(complete.snapshot().approvesSourceCode("legacy"));
        assertNull(ImportAdmissionPolicy.normalizeSourceCode("legacy,crm"), "区切りを含む code は無い");
    }

    /**
     * 指紋の golden vector。source code は小文字化して ASCII の昇順に並べる（{@code -}（0x2D）＜数字＜{@code _}（0x5F）＜英小文字）。
     * 正規形を変える時は版を上げる（token と監査の {@code sources=} が別の値になる）。
     */
    @Test
    void 指紋の正規形はgolden_vectorと一致し順序と大小と重複に依らない() {
        assertEquals("nf06-import-admission-v2\ntenant-id=default\nentity=CUSTOMER\nschema-version=ses-import-v1\n"
                        + "source-codes=crm,crm-2,crm2,crm_2\n",
                ImportAdmissionPolicy.canonicalContent("default", List.of("crm2", "crm_2", "crm", "crm-2")));
        ImportAdmissionPolicy.Snapshot snapshot = ImportAdmissionPolicy.evaluate("default",
                List.of("CRM_2", "crm-2", " Crm ", "crm2", "crm")).snapshot();
        assertEquals("d8a5dcc82157b6da0b471e4c5e59f4f901050696a376d3fff76213663f95e803", snapshot.fingerprint());
        assertEquals("d8a5dcc82157b6da", snapshot.fingerprintPrefix());
        assertFalse(snapshot.fingerprint().equals(ImportAdmissionPolicy.evaluate("tenant-a",
                List.of("crm", "crm-2", "crm2", "crm_2")).snapshot().fingerprint()), "tenant が違えば別の指紋");
    }

    private static ImportAdmissionSettingSource source(List<String> codes) {
        return new ImportAdmissionSettingSource.Property(properties(codes), FeatureEnablementTenant.fixed("tenant-a"));
    }

    private static ImportAdmissionProperties properties(List<String> codes) {
        ImportAdmissionProperties properties = new ImportAdmissionProperties();
        properties.setSourceCodes(codes);
        return properties;
    }

    private static FeatureEnablementSnapshotHolder holder(String value) {
        FeatureEnablementProperties properties = new FeatureEnablementProperties();
        properties.setSource(FeatureEnablementProperties.Source.DATABASE);
        FeatureEnablementSnapshotHolder holder = new FeatureEnablementSnapshotHolder(null,
                FeatureEnablementTenant.fixed("tenant-a"), properties, new FeatureEnablementOverlay(),
                Clock.fixed(Instant.parse("2026-12-10T03:00:00Z"), ZoneOffset.UTC));
        holder.replace(snapshot(value));
        return holder;
    }

    private static FeatureEnablementSnapshot snapshot(String value) {
        Instant now = Instant.parse("2026-12-10T03:00:00Z");
        return new FeatureEnablementSnapshot(1L, now, now, true, Map.of(), value == null ? Map.of()
                : Map.of("nf06.import-admission.source-codes", value), Map.of(), Map.of());
    }

    private static void assertDenied(org.junit.jupiter.api.function.Executable call) {
        BusinessException failure = assertThrows(BusinessException.class, call);
        assertEquals(403, failure.getCode());
        assertEquals("error.import.sourceNotApproved", failure.getMessageKey());
    }
}
