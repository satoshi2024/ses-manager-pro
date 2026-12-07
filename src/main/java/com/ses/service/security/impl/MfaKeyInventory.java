package com.ses.service.security.impl;

import com.ses.config.MfaSecurityProperties;
import com.ses.entity.UserMfa;
import com.ses.mapper.UserMfaMapper;
import com.ses.service.security.AuthenticationMetrics;
import com.ses.service.security.impl.MfaKeyMaterial.Purpose;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * MFA の鍵の設定と、DB の登録の照合（ENT-AUTH-E B17）。鍵を外した・取り違えたまま起動すると、その鍵で登録した人が全員ログインできなくなる
 * ため、prod は起動の時に確かめて止める（{@code ProductionSecurityConfigurationValidator}）。必須の設定は増やさない。鍵・secret を文言に
 * 出さない。
 */
@Slf4j
@Component
public class MfaKeyInventory {

    /**
     * 1行だけが壊れている場合と区別するため、版ごとに数行を復号する（1行でも復号できれば、鍵の値は合っている）。1行しか無い版は、破損か鍵の
     * 取り違えかを区別できないため、他のどの登録も復号できない時だけ止める（ENT-AUTH-E2 P3-2）。起動した時は ERROR の log と metric
     * （{@code ses.auth.mfa.key.mismatch}）で知らせる（緊急の口座の1行だけがその版かもしれない。E3 P3-13）。
     */
    private static final int SAMPLES = 20;

    private final UserMfaMapper userMfaMapper;
    private final MfaKeyMaterial keyMaterial;

    public MfaKeyInventory(UserMfaMapper userMfaMapper, MfaSecurityProperties properties) {
        this.userMfaMapper = userMfaMapper;
        this.keyMaterial = new MfaKeyMaterial(properties);
    }

    /** 起動を止めない不一致の計数。未配線（単体の生成）なら数えない。 */
    private AuthenticationMetrics authenticationMetrics;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAuthenticationMetrics(AuthenticationMetrics authenticationMetrics) {
        this.authenticationMetrics = authenticationMetrics;
    }

    /** 問題（直し方つき。無ければ空）。 */
    public List<String> problems() {
        List<String> problems = new ArrayList<>();
        try {
            List<String> wrongKeys = new ArrayList<>();
            List<String> undecided = new ArrayList<>();
            boolean opened = false;
            for (String version : userMfaMapper.selectSecretKeyVersions()) {
                if (!keyMaterial.hasKey(version)) {
                    problems.add("認証アプリの登録の鍵（version " + version + "）が設定にありません。登録した時の鍵を MFA_ENCRYPTION_KEY"
                            + "（v1）か MFA_KEYRING_V2・MFA_KEYRING_V3 に戻してください");
                    continue;
                }
                List<UserMfa> samples = userMfaMapper.selectSamplesByKeyVersion(version, SAMPLES);
                if (samples.isEmpty()) {
                    continue;
                }
                if (opensAny(samples)) {
                    opened = true;
                } else {
                    (samples.size() > 1 ? wrongKeys : undecided).add(version);
                }
            }
            if (!opened) {
                wrongKeys.addAll(undecided);
            } else {
                undecided.forEach(version -> {
                    log.error("[MFA] 認証アプリの登録の鍵（version {}）で復号できない登録が1件あります。登録の破損か鍵の取り違えです。"
                            + "起動は止めませんが、その利用者（緊急の口座かもしれません）は確認コードで入れません", version);
                    if (authenticationMetrics != null) {
                        authenticationMetrics.mfaKeyMismatch();
                    }
                });
            }
            wrongKeys.forEach(version -> problems.add("認証アプリの登録の鍵（version " + version + "）の値が、登録した時と違います。"
                    + "secret store の値を、登録した時の鍵に戻してください"));
            for (String version : userMfaMapper.selectRecoveryCodeKeyVersions()) {
                if (!keyMaterial.hasKey(version)) {
                    problems.add("回復コードの鍵（version " + version + "）が設定にありません。登録した時の鍵を MFA_ENCRYPTION_KEY（v1）か "
                            + "MFA_KEYRING_V2・MFA_KEYRING_V3 に戻してください");
                }
            }
        } catch (RuntimeException e) {
            log.error("[MFA] 鍵と登録の照合に失敗しました", e);
            problems.add("認証アプリの登録と鍵を照合できません（DB を確かめてください）");
        }
        return problems;
    }

    private boolean opensAny(List<UserMfa> samples) {
        for (UserMfa sample : samples) {
            try {
                keyMaterial.decrypt(sample.getEncryptedTotpSecret(), sample.getTenantId(), sample.getUserId(), Purpose.ACTIVE);
                return true;
            } catch (IllegalStateException undecryptable) {
                log.warn("[MFA] 登録を復号できません: userId={} keyVersion={}", sample.getUserId(), sample.getSecretKeyVersion());
            }
        }
        return false;
    }
}
