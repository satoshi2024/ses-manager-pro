package com.ses.importcenter.metadata;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.LogRedaction;
import com.ses.common.util.SecurityUtils;
import com.ses.importcenter.foundation.ImportEncoding;
import com.ses.importcenter.foundation.ImportEntity;
import com.ses.importcenter.foundation.SesImportV1Schema;
import com.ses.service.AuditLogService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 本番の取込admission port（Q-5）。既定はdeny。
 *
 * <p>取込元の許可の名単（{@link ImportAdmissionSettingSource}。prod は画面で管理者が変える設定
 * {@code nf06.import-admission.source-codes}）が {@link ImportAdmissionPolicy} で有効と評価され、かつ現在のtenantが設定のtenantと一致し、
 * source codeが名単に含まれる場合だけ受け付ける。それ以外（未設定・形式不正・件数の超過・名単に無いsource・対象外entity）は全て
 * 403（{@code error.import.sourceNotApproved}）で、raw bodyを読む前に拒否する（fail-closed）。
 *
 * <p>判定結果は監査へ残す。許可は{@code recordRequired}で、記録できなければ許可しない（503）。拒否はbest-effortで記録し、
 * 記録の成否にかかわらず拒否する。監査には名単の指紋の先頭16桁・source code・phase・固定の理由コードだけを書き、CSV本文や
 * hash全体は書かない（content phaseはsource SHA-256の先頭12桁だけ）。
 *
 * <p>名単は要求ごとに源から読み、名単の変更は再起動なしに次の要求から効く（ENT-FE-C2）。content phaseでも評価をやり直し、token発行の
 * 後に名単（tenant・source code・entity・schema の指紋）が変わっていれば拒否する。名単が無ければ NF06 の開放の条件も成り立たず、NF06
 * 全体が閉じる（404。D-8）。本 port の拒否はその閉鎖の書込みの前と、閉鎖と同時の要求の多重防御になる。
 */
@Component
public final class ApprovedSourceImportAdmissionPort implements ImportAdmissionPort {
    static final String AUDIT_METHOD = "ADMISSION";
    static final String AUDIT_URI = "/api/import-center/uploads";
    static final String ALLOWED_CODE = "IMPORT_ADMISSION_ALLOWED";
    static final String DENIED_CODE = "IMPORT_ADMISSION_DENIED";
    static final String TOKEN_PREFIX = "nf06-admission:";
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ApprovedSourceImportAdmissionPort.class);

    private final ImportAdmissionSettingSource source;
    private final ObjectProvider<AuditLogService> auditProvider;
    private final AuditLogService fixedAudit;

    @Autowired
    public ApprovedSourceImportAdmissionPort(ImportAdmissionSettingSource source,
                                             ObjectProvider<AuditLogService> auditProvider) {
        this(source, auditProvider, null);
    }

    /** test用。源と監査を差し替える（auditがnullなら許可は記録できないため常に503になる）。 */
    ApprovedSourceImportAdmissionPort(ImportAdmissionSettingSource source, AuditLogService audit) {
        this(source, null, audit);
    }

    private ApprovedSourceImportAdmissionPort(ImportAdmissionSettingSource source,
                                              ObjectProvider<AuditLogService> auditProvider,
                                              AuditLogService fixedAudit) {
        this.source = java.util.Objects.requireNonNull(source, "source");
        this.auditProvider = auditProvider;
        this.fixedAudit = fixedAudit;
    }

    @Override
    public ImportAdmissionToken admitBeforeBody(ImportAuthorizedContext context, ImportUploadSource source,
                                                ImportEntity entity, String schemaVersion, ImportEncoding encoding) {
        String sourceCode = source == null ? null : ImportAdmissionPolicy.normalizeSourceCode(source.sourceCode());
        if (context == null || source == null || sourceCode == null || entity == null || schemaVersion == null
                || encoding == null) {
            throw deny("BEFORE_BODY", null, sourceCode, "request.invalid");
        }
        ImportAdmissionPolicy.Evaluation evaluation = this.source.current();
        if (!evaluation.complete()) {
            throw deny("BEFORE_BODY", null, sourceCode, "setting." + firstViolation(evaluation));
        }
        ImportAdmissionPolicy.Snapshot allowed = evaluation.snapshot();
        if (!allowed.tenantId().equals(context.tenantId())) {
            throw deny("BEFORE_BODY", allowed, sourceCode, "tenant.notApproved");
        }
        if (entity != ImportAdmissionPolicy.APPROVED_ENTITY || !SesImportV1Schema.VERSION.equals(schemaVersion)) {
            throw deny("BEFORE_BODY", allowed, sourceCode, "entity.notApproved");
        }
        if (!allowed.approvesSourceCode(sourceCode)) {
            throw deny("BEFORE_BODY", allowed, sourceCode, "source.notApproved");
        }
        auditAllowed("BEFORE_BODY", allowed, sourceCode, null);
        return new ImportAdmissionToken(context.tenantId(), context.actorUserId(), context.legalEntityId(),
                source.id(), source.version(), entity, schemaVersion, encoding,
                bindingPrefix(allowed) + UUID.randomUUID());
    }

    @Override
    public ImportAdmissionManifest admitContent(ImportAdmissionToken token, String sourceSha256) {
        if (token == null || token.fixtureKey() == null || sourceSha256 == null
                || !SHA256.matcher(sourceSha256).matches()) {
            throw deny("CONTENT", null, null, "request.invalid");
        }
        ImportAdmissionPolicy.Evaluation evaluation = source.current();
        if (!evaluation.complete()) {
            throw deny("CONTENT", null, null, "setting." + firstViolation(evaluation));
        }
        ImportAdmissionPolicy.Snapshot allowed = evaluation.snapshot();
        if (!token.fixtureKey().startsWith(bindingPrefix(allowed))
                || !allowed.tenantId().equals(token.tenantId())
                || token.entity() != ImportAdmissionPolicy.APPROVED_ENTITY
                || !SesImportV1Schema.VERSION.equals(token.schemaVersion())) {
            throw deny("CONTENT", allowed, null, "token.notBound");
        }
        auditAllowed("CONTENT", allowed, null, sourceSha256.substring(0, 12));
        return new ImportAdmissionManifest(token.fixtureKey(), token.tenantId(), token.legalEntityId(),
                token.sourceSystemId(), token.sourceVersion(), ImportEntity.CUSTOMER, SesImportV1Schema.VERSION,
                token.encoding(), sourceSha256, null, null, null, null, "A1A_CONTENT");
    }

    /** tokenを発行時の名単（tenant・source code・entity・schema の指紋の先頭16桁）へ束縛する接頭辞。 */
    private static String bindingPrefix(ImportAdmissionPolicy.Snapshot allowed) {
        return TOKEN_PREFIX + allowed.fingerprintPrefix() + ":";
    }

    private static String firstViolation(ImportAdmissionPolicy.Evaluation evaluation) {
        return evaluation.violations().isEmpty() ? "unavailable" : evaluation.violations().get(0);
    }

    private void auditAllowed(String phase, ImportAdmissionPolicy.Snapshot allowed, String sourceCode, String shaPrefix) {
        AuditLogService audit = audit();
        String uri = auditUri(phase, prefix(allowed), sourceCode, "ALLOWED", null, shaPrefix);
        if (audit == null) {
            log.error("[取込] admission許可を監査へ記録できないため受け付けません: phase={} reason=auditUnavailable", phase);
            throw BusinessException.of(503, "error.import.auditUnavailable");
        }
        try {
            audit.recordRequired(SecurityUtils.currentUsername(), AUDIT_METHOD, uri, 200, ALLOWED_CODE, true);
        } catch (RuntimeException failure) {
            log.error("[取込] admission許可の監査記録に失敗したため受け付けません: phase={} exceptionType={}",
                    phase, LogRedaction.exceptionType(failure));
            throw BusinessException.of(503, "error.import.auditUnavailable");
        }
    }

    private BusinessException deny(String phase, ImportAdmissionPolicy.Snapshot allowed, String sourceCode, String reason) {
        log.warn("[取込] admissionを拒否しました: phase={} reason={}", phase, reason);
        AuditLogService audit = audit();
        if (audit != null) {
            try {
                audit.record(SecurityUtils.currentUsername(), AUDIT_METHOD,
                        auditUri(phase, prefix(allowed), sourceCode, "DENIED", reason, null), 403, DENIED_CODE, false);
            } catch (RuntimeException failure) {
                log.warn("[取込] admission拒否の監査記録に失敗しました（拒否は維持）: exceptionType={}",
                        LogRedaction.exceptionType(failure));
            }
        }
        return BusinessException.of(403, "error.import.sourceNotApproved");
    }

    private AuditLogService audit() {
        if (fixedAudit != null) return fixedAudit;
        return auditProvider == null ? null : auditProvider.getIfAvailable();
    }

    private static String prefix(ImportAdmissionPolicy.Snapshot allowed) {
        return allowed == null ? null : allowed.fingerprintPrefix();
    }

    /** {@code t_audit_log.uri}（500文字）へ収まる固定形式。値は形式検査済みの指紋・codeだけを入れる。 */
    static String auditUri(String phase, String fingerprint, String sourceCode, String result, String reason,
                           String shaPrefix) {
        StringBuilder uri = new StringBuilder(AUDIT_URI).append(";phase=").append(phase)
                .append(";result=").append(result)
                .append(";sources=").append(fingerprint == null ? "-" : fingerprint)
                .append(";source=").append(sourceCode == null ? "-" : sourceCode);
        if (reason != null) uri.append(";reason=").append(reason);
        if (shaPrefix != null) uri.append(";sha=").append(shaPrefix);
        return uri.length() <= 500 ? uri.toString() : uri.substring(0, 500);
    }
}
