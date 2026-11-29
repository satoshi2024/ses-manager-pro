package com.ses.service.security.impl;

import com.ses.config.MfaSecurityProperties;
import com.ses.entity.UserMfa;
import com.ses.mapper.UserMfaMapper;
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

    /** 1行だけが壊れている場合と区別するため、版ごとに数行を復号する（1行でも復号できれば、鍵の値は合っている）。 */
    private static final int SAMPLES = 20;

    private final UserMfaMapper userMfaMapper;
    private final MfaKeyMaterial keyMaterial;

    public MfaKeyInventory(UserMfaMapper userMfaMapper, MfaSecurityProperties properties) {
        this.userMfaMapper = userMfaMapper;
        this.keyMaterial = new MfaKeyMaterial(properties);
    }

    /** 問題（直し方つき。無ければ空）。 */
    public List<String> problems() {
        List<String> problems = new ArrayList<>();
        try {
            for (String version : userMfaMapper.selectSecretKeyVersions()) {
                if (!keyMaterial.hasKey(version)) {
                    problems.add("認証アプリの登録の鍵（version " + version + "）が設定にありません。登録した時の鍵を MFA_ENCRYPTION_KEY"
                            + "（v1）か MFA_KEYRING_V2・MFA_KEYRING_V3 に戻してください");
                } else if (!opensAny(userMfaMapper.selectSamplesByKeyVersion(version, SAMPLES))) {
                    problems.add("認証アプリの登録の鍵（version " + version + "）の値が、登録した時と違います。secret store の値を、登録した"
                            + "時の鍵に戻してください");
                }
            }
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
        return samples.isEmpty();
    }
}
