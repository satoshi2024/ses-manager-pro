package com.ses.privacy.foundation;

import java.util.Map;

/**
 * production の trust anchor registry（W-3）。key は {@code authorityId + ":" + keyId}。
 *
 * <p>trust 文書を設定しない間は空（anchor を登録しない）。空なら全ての policy が {@code UNKNOWN_TRUST_ANCHOR}
 * （{@code POLICY_DRIFT}）に閉じる。AWS KMS（非対称署名）の anchor は {@code PrivacyTrustSource} の adapter
 * （{@code KmsPrivacyTrustSource}）が trust 文書から作る（REG・REL・説明照会が同じ Bean を使う）。
 */
public interface ProductionPolicyTrustRegistry {
    Map<String, TrustedAuthority> anchors();
}
