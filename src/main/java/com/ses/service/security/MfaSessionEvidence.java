package com.ses.service.security;

import jakarta.servlet.http.HttpSession;

import java.io.Serializable;
import java.time.Instant;

/**
 * local の第二要素を確かめた証拠（ENT-AUTH-D A1）。session の属性 {@value #SESSION_ATTRIBUTE} に1つの値として置くため、読む側は
 * 「誰の・何で・いつ」を途中の状態なしに読める（印を分けて置くと、清印と立印の間に組み合わせの崩れた状態が見える）。
 *
 * <p>証拠は本人（{@code sys_user.id} と tenant）に結び付き、別の主体の session では効かない
 * （{@link AuthenticationAssuranceResolver}）。IdP の保証（{@code OidcLoginUser.isMfaAssured}）とは別の事実で、互いに代用しない。</p>
 *
 * @param userId     確かめた本人
 * @param tenantId   確かめた本人の tenant
 * @param method     確かめた方法
 * @param verifiedAt 確かめた時刻（覚えた端末では、その端末で最後に6桁を確かめた時刻）
 * @param restrictedUntil この登録を権限の高い操作の確認に使えるようになる時刻（制限が無ければ null。{@link MfaService#restrictedUntil}）
 */
public record MfaSessionEvidence(Long userId, String tenantId, MfaEvidenceMethod method, Instant verifiedAt,
                                 Instant restrictedUntil) implements Serializable {

    public static final String SESSION_ATTRIBUTE = "SES_MFA_EVIDENCE";

    public MfaSessionEvidence {
        if (userId == null || tenantId == null || tenantId.isBlank() || method == null || verifiedAt == null) {
            throw new IllegalArgumentException("第二要素の証拠には本人・tenant・方法・時刻が必要です");
        }
    }

    /** 制限の無い証拠。 */
    public MfaSessionEvidence(Long userId, String tenantId, MfaEvidenceMethod method, Instant verifiedAt) {
        this(userId, tenantId, method, verifiedAt, null);
    }

    /** 指定の本人に結び付いた証拠（無い・別の本人の・形の違う値なら null）。session が無効なら {@link IllegalStateException}。 */
    public static MfaSessionEvidence of(HttpSession session, Long userId, String tenantId) {
        if (session == null || userId == null || tenantId == null) {
            return null;
        }
        return session.getAttribute(SESSION_ATTRIBUTE) instanceof MfaSessionEvidence evidence
                && userId.equals(evidence.userId()) && tenantId.equals(evidence.tenantId()) ? evidence : null;
    }
}
