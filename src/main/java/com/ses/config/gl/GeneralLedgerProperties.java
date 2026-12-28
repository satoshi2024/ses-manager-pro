package com.ses.config.gl;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 自社向け会計帳簿（general-ledger）の機能スイッチ。
 *
 * <p>既定は {@code false}。OFF の間は会計帳簿の画面・API・サイドバー・業務連携（入金締め確認・
 * 業務月次締め解除ガード・定期点検バッチ）のすべてが無効となり、既存の動作と数値を一切変えない。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.general-ledger")
public class GeneralLedgerProperties {

    /** 機能スイッチ（環境変数 {@code GENERAL_LEDGER_ENABLED}）。既定 false。 */
    private boolean enabled = false;
}
