package com.ses.service.provider.impl;

import com.ses.entity.ExternalAccountReference;
import com.ses.service.provider.ExternalAccountProviderClient;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * 未配線・未知の外部プロバイダ設定では外部状態を確認できないことを表す。
 *
 * <p>{@code external-account.provider=none} は「外部アカウントに接続しない」決定（#697）で、
 * 失効は人が行い確認結果を記録する手動確認待ちにする。それ以外（未知の設定・prodでのmock）は
 * 設定の誤りとして従来どおり fail-closed（送信失敗・警報）にする。</p>
 */
@Service
@Conditional(FailClosedExternalAccountProviderCondition.class)
public class FailClosedExternalAccountProviderClient implements ExternalAccountProviderClient {

    private final Environment environment;

    public FailClosedExternalAccountProviderClient(Environment environment) {
        this.environment = environment;
    }

    @Override
    public boolean manualConfirmationOnly() {
        return environment != null
                && "none".equalsIgnoreCase(environment.getProperty("external-account.provider", "mock"));
    }

    @Override
    public boolean requestRevoke(ExternalAccountReference accountRef) {
        return false;
    }

    @Override
    public RevokeConfirmationStatus checkRevokeConfirmation(ExternalAccountReference accountRef) {
        return RevokeConfirmationStatus.UNKNOWN;
    }

}
