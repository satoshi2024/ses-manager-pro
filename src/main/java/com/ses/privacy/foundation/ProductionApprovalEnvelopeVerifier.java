package com.ses.privacy.foundation;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * production向けpolicy候補（照会の current 候補と、NF07-REG の登録・有効化の対象）だけを検証するpackage内wrapper。
 * Spring Beanには登録しない。
 */
final class ProductionApprovalEnvelopeVerifier {
    private final Map<String, TrustedAuthority> productionTrustAnchors;
    private final RevocationStatusProvider productionRevocations;
    private final ProductionEnvironmentGuard environmentGuard;
    private final Clock trustedClock;
    /** envelope の申請者と承認者の分離を求めるか（{@code privacy.two-person-rule.enabled}。既定 false）。 */
    private final BooleanSupplier twoPersonRuleEnabled;

    /** 二人の確認を求める従来の生成（設定を渡さない場合。厳しい側）。 */
    ProductionApprovalEnvelopeVerifier(Map<String, TrustedAuthority> productionTrustAnchors,
                                       RevocationStatusProvider productionRevocations,
                                       ProductionEnvironmentGuard environmentGuard,
                                       Clock trustedClock) {
        this(productionTrustAnchors, productionRevocations, environmentGuard, trustedClock, () -> true);
    }

    ProductionApprovalEnvelopeVerifier(Map<String, TrustedAuthority> productionTrustAnchors,
                                       RevocationStatusProvider productionRevocations,
                                       ProductionEnvironmentGuard environmentGuard,
                                       Clock trustedClock,
                                       BooleanSupplier twoPersonRuleEnabled) {
        this.productionTrustAnchors = productionTrustAnchors == null
                ? Map.of() : Map.copyOf(productionTrustAnchors);
        this.productionRevocations = productionRevocations;
        this.environmentGuard = Objects.requireNonNull(environmentGuard, "environmentGuard must not be null");
        this.trustedClock = Objects.requireNonNull(trustedClock, "trustedClock must not be null");
        this.twoPersonRuleEnabled = twoPersonRuleEnabled == null ? () -> true : twoPersonRuleEnabled;
    }

    private boolean twoPersonRuleEnabled() {
        try {
            return twoPersonRuleEnabled.getAsBoolean();
        } catch (RuntimeException e) {
            return true;
        }
    }

    VerifiedPolicyMetadata verifyCurrentCandidate(TrustedCallerContext caller,
                                                   PolicyLookupResult lookup,
                                                   String expectedPolicyId,
                                                   String expectedScope,
                                                   String expectedDataElementId,
                                                   String expectedAction,
                                                   String expectedProvider) {
        environmentGuard.requireProductionProfile();
        if (caller == null || caller.actorRole() != TrustedActorRole.ROLE_ADMIN
                || caller.tenantId().isBlank() || caller.actorId().isBlank()) {
            throw failure(PolicyFailureReason.UNAUTHORIZED_ACTOR_ROLE, "許可された呼び出し元が必要です");
        }
        return verifyCurrent(caller.tenantId(), lookup, expectedPolicyId, expectedScope, expectedDataElementId,
                expectedAction, expectedProvider);
    }

    /**
     * 内部判定 port（NF07-NF08-LINK、{@link ProductionPolicyEnforcementService}）の current 候補の検証。説明照会
     * （{@link #verifyCurrentCandidate}）と同じ検証を、呼出し元の役割ではなく判定対象の tenant だけに束縛して行う
     * （計画 §8: 一般利用者の送信からも呼ぶため privacy 管理者を要求せず、説明 DTO も返さない）。
     */
    VerifiedPolicyMetadata verifyCurrentForEnforcement(String tenantId,
                                                       PolicyLookupResult lookup,
                                                       String expectedPolicyId,
                                                       String expectedScope,
                                                       String expectedDataElementId,
                                                       String expectedAction,
                                                       String expectedProvider) {
        environmentGuard.requireProductionProfile();
        if (tenantId == null || tenantId.isBlank()) {
            throw failure(PolicyFailureReason.TENANT_MISMATCH, "判定対象のtenantが必要です");
        }
        return verifyCurrent(tenantId, lookup, expectedPolicyId, expectedScope, expectedDataElementId,
                expectedAction, expectedProvider);
    }

    /** current 候補の lookup・tenant・policy ID・revision・digest を確かめ、署名の検証へ進む（照会と内部判定で共通）。 */
    private VerifiedPolicyMetadata verifyCurrent(String tenantId,
                                                 PolicyLookupResult lookup,
                                                 String expectedPolicyId,
                                                 String expectedScope,
                                                 String expectedDataElementId,
                                                 String expectedAction,
                                                 String expectedProvider) {
        if (lookup == null) {
            throw failure(PolicyFailureReason.POLICY_NOT_FOUND, "現在のpolicy候補がありません");
        }
        if (lookup.status() == null) {
            throw failure(PolicyFailureReason.POLICY_NOT_FOUND, "policy lookup statusを確認できません");
        }
        if (lookup.status() != PolicyLookupResult.LookupStatus.CURRENT_CANDIDATE) {
            PolicyFailureReason reason = switch (lookup.status()) {
                case STORE_UNAVAILABLE -> PolicyFailureReason.STORE_UNAVAILABLE;
                case UNAPPROVED -> PolicyFailureReason.POLICY_UNAPPROVED;
                case NOT_FOUND -> PolicyFailureReason.POLICY_NOT_FOUND;
                case CURRENT_CANDIDATE -> throw new IllegalStateException("unreachable lookup status");
            };
            throw failure(reason, "承認済みcurrent policy候補がありません");
        }

        PolicyApprovalEnvelope candidate = lookup.currentEnvelope();
        if (candidate == null || lookup.currentRevision() == null || lookup.currentDigest() == null) {
            throw failure(PolicyFailureReason.POLICY_NOT_FOUND, "current policy候補の情報が不足しています");
        }
        environmentGuard.requireProductionAudience(candidate.metadata().audience());
        if (!tenantId.equals(candidate.metadata().tenantId())) {
            throw failure(PolicyFailureReason.TENANT_MISMATCH, "呼び出し元とpolicyのtenantが一致しません");
        }
        if (expectedPolicyId == null || !candidate.policyId().equals(expectedPolicyId)) {
            throw failure(PolicyFailureReason.POLICY_ID_MISMATCH, "policy IDが期待値と一致しません");
        }
        if (!candidate.metadata().revision().equals(lookup.currentRevision())) {
            throw failure(PolicyFailureReason.REVISION_MISMATCH, "policy revisionが一致しません");
        }
        String canonicalDigest = ApprovalEnvelopeCanonicalizer.digest(
                ApprovalEnvelopeCanonicalizer.canonicalBytes(candidate));
        if (!canonicalDigest.equals(lookup.currentDigest())) {
            throw failure(PolicyFailureReason.DIGEST_MISMATCH, "policy digestが一致しません");
        }
        return verifySigned(candidate, tenantId, expectedScope, expectedDataElementId, expectedAction,
                expectedProvider);
    }

    /**
     * policy 登録（NF07-REG）の検証。保存する前の envelope を、照会と同じ trust anchor・失効状態・時刻・署名・SoD（二人の確認の設定に従う）の規則で
     * 確かめる（verify-then-store）。束縛（scope・data element・action・provider）は envelope 自身の値で、登録する行の key になる。
     * audience が {@code PRODUCTION} でなければ {@code SCOPE_MISMATCH}、tenant が登録者の tenant と違えば {@code TENANT_MISMATCH}。
     */
    VerifiedPolicyMetadata verifyForRegistration(String expectedTenant, PolicyApprovalEnvelope candidate) {
        environmentGuard.requireProductionProfile();
        if (candidate == null) {
            throw failure(PolicyFailureReason.POLICY_NOT_FOUND, "登録するpolicyがありません");
        }
        if (!ProductionEnvironmentGuard.PRODUCTION_AUDIENCE.equals(candidate.metadata().audience())) {
            throw failure(PolicyFailureReason.SCOPE_MISMATCH, "production policy audienceが一致しません");
        }
        if (expectedTenant == null || expectedTenant.isBlank()
                || !expectedTenant.equals(candidate.metadata().tenantId())) {
            throw failure(PolicyFailureReason.TENANT_MISMATCH, "登録者とpolicyのtenantが一致しません");
        }
        return verifySigned(candidate, expectedTenant, candidate.metadata().scope(), candidate.dataElementId(),
                candidate.action(), candidate.providerId());
    }

    /** schema・trust anchor・範囲・時刻・失効状態・署名・SoD・束縛の検証（照会と登録で同じ順序）。 */
    private VerifiedPolicyMetadata verifySigned(PolicyApprovalEnvelope candidate, String expectedTenant,
                                                String expectedScope, String expectedDataElementId,
                                                String expectedAction, String expectedProvider) {
        Instant now = trustedClock.instant();
        PurePolicyVerificationKernel.verifySchemaVersion(candidate.metadata());
        String anchorId = candidate.metadata().authorityId() + ":" + candidate.metadata().keyId();
        TrustedAuthority anchor = productionTrustAnchors.get(anchorId);
        if (anchor == null) {
            throw failure(PolicyFailureReason.UNKNOWN_TRUST_ANCHOR, "production Trust Anchorが登録されていません");
        }
        if (!Ed25519PublicKeys.isEd25519(anchor.publicKey())) {
            // adapter が Configured registry を使わずに Ed25519 以外の鍵を返しても anchor として扱わない（RB-NF07-REG review P3-2）
            throw failure(PolicyFailureReason.UNKNOWN_TRUST_ANCHOR, "production Trust AnchorがEd25519の鍵ではありません");
        }
        PurePolicyVerificationKernel.verifyAnchorIdentity(candidate.metadata(), anchor);
        PurePolicyVerificationKernel.verifyAuthorityScope("POLICY", candidate.dataElementId(),
                candidate.metadata(), candidate.action(), candidate.providerId(), anchor);
        PurePolicyVerificationKernel.verifyTimeWindow(now, anchor, candidate.metadata());

        if (productionRevocations == null) {
            throw failure(PolicyFailureReason.REVOCATION_PROVIDER_ERROR, "production失効確認providerがありません");
        }
        RevocationStatus keyStatus;
        RevocationStatus envelopeStatus;
        String envelopeReference = candidate.metadata().revocationReference();
        try {
            keyStatus = productionRevocations.statusOf(anchorId);
            // envelope の参照に ':' を含む値は鍵の ID（authorityId:keyId）の名前空間と区別できないため照会せず UNKNOWN にする
            // （anchor ID と同じ参照が鍵の状態で ACTIVE にならない。RB-NF07-TRUST-KMS review P2-1）
            envelopeStatus = RevocationReferences.isEnvelopeReference(envelopeReference)
                    ? productionRevocations.statusOf(envelopeReference) : RevocationStatus.UNKNOWN;
        } catch (RuntimeException unavailable) {
            throw new PolicySecurityException(PolicyFailureReason.REVOCATION_PROVIDER_ERROR,
                    "production失効確認providerを利用できません", unavailable);
        }
        PurePolicyVerificationKernel.verifyRevocationStatus(keyStatus, envelopeStatus);
        // 本番は canonical bytes の digest 声明への署名だけを受け付ける（KMS の RAW は 4096 bytes まで。NF07-TRUST）
        PurePolicyVerificationKernel.verifyProductionPolicySignature(anchor,
                ApprovalEnvelopeCanonicalizer.canonicalBytes(candidate), candidate.signature());
        PurePolicyVerificationKernel.verifyPolicySoD(candidate.metadata(), twoPersonRuleEnabled());
        PurePolicyVerificationKernel.verifyPolicyBindings(candidate, expectedTenant, expectedScope,
                expectedDataElementId, expectedAction, expectedProvider);

        String verifiedDigest = ApprovalEnvelopeCanonicalizer.digest(
                ApprovalEnvelopeCanonicalizer.canonicalBytes(candidate));
        return new VerifiedPolicyMetadata(candidate.metadata().tenantId(), candidate.policyId(),
                candidate.policyVersion(), verifiedDigest, candidate.dataElementId(), candidate.action(),
                candidate.providerId(), candidate.metadata().scope(), candidate.metadata().effectiveAt(),
                PurePolicyVerificationKernel.calculateEffectiveExpiry(candidate.metadata().expiresAt(), anchor.validUntil()),
                candidate.retentionRule(), candidate.disposition());
    }

    private static PolicySecurityException failure(PolicyFailureReason reason, String message) {
        return new PolicySecurityException(reason, message);
    }
}
