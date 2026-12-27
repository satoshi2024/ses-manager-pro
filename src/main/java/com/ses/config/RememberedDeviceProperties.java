package com.ses.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 端末を覚えて、次のログインの確認コード（6桁）を省略する機能の値（#1527）。ログインの方式が LOCAL の時だけ働く。全て既定で動き、本番で
 * 必須の設定は無い。
 *
 * <p>管理者は、ここに書いても対象にならない（{@code RememberedDevicePolicy}）。prod は、管理者・知らないロール・範囲の外の日数を
 * 起動時に拒む（{@code ProductionSecurityConfigurationValidator}）。</p>
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.security.remembered-device")
public class RememberedDeviceProperties {

    /** 日数の上限（最後に6桁を確かめてから）。 */
    public static final int MAX_DAYS = 30;

    /** 機能を使うか。false にすると、覚えた端末でも次のログインから毎回6桁を求める。 */
    private boolean enabled = true;
    /** 最後に6桁を確かめてから、省略してよい日数（1〜30）。短くすると、既に覚えた端末にもすぐ効く。 */
    private int days = MAX_DAYS;
    /** 省略を選べるロール。外したロールの人は、次のログインから6桁が要る。 */
    private List<String> roles = List.of("営業", "HR", "マネージャー", "要員");
}
