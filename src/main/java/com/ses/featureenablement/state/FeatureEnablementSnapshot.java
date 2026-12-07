package com.ses.featureenablement.state;

import com.ses.config.feature.Feature;

import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * 開放状態と設定を memory に読み込んだもの（design §3.2）。filter の hot path はこれだけを読む。
 *
 * @param generation    世代（世代の行が無ければ 0）
 * @param loadedAt      DB から読み込んだ時刻
 * @param verifiedAt    最後に DB を読めた時刻（世代が変わらず読み直さなかった poll でも更新する。古さの判定に使う）
 * @param masterAllowed 総スイッチ（{@code FEATURE_ENABLEMENT_ALLOWED}）が許可か
 * @param units         開放単位ごとの開放状態（行の無い開放単位は含めない）
 * @param settings      管理者が画面で変える設定（値のある key だけ。未設定は含めない）
 */
public record FeatureEnablementSnapshot(long generation, Instant loadedAt, Instant verifiedAt, boolean masterAllowed,
                                        Map<Feature, UnitView> units, Map<String, String> settings) {

    public FeatureEnablementSnapshot {
        units = units.isEmpty() ? Map.of() : Map.copyOf(new EnumMap<>(units));
        settings = Map.copyOf(settings);
    }

    /** 何も読めていない snapshot（全て閉。最初の読込みに失敗した時）。 */
    public static FeatureEnablementSnapshot empty(Instant now, boolean masterAllowed) {
        return new FeatureEnablementSnapshot(-1L, now, Instant.EPOCH, masterAllowed, Map.of(), Map.of());
    }

    /** 開放単位の状態（行が無ければ CLOSED）。 */
    public UnitView unit(Feature feature) {
        UnitView view = units.get(feature);
        return view == null ? UnitView.closed() : view;
    }

    /** 設定の値（未設定は空）。 */
    public Optional<String> setting(String key) {
        return Optional.ofNullable(settings.get(key));
    }

    /** 最後に読めた時刻を更新した写し（世代が変わらなかった poll）。 */
    public FeatureEnablementSnapshot verifiedAt(Instant now) {
        return new FeatureEnablementSnapshot(generation, loadedAt, now, masterAllowed, units, settings);
    }

    /**
     * 開放単位の開放状態の見え方。
     *
     * @param state             開放状態
     * @param version           行の版（行が無ければ -1）
     * @param unverifiableSince 評価できない状態の始まり（非 NULL なら閉）
     * @param closedReason      閉鎖の理由の code
     * @param configFingerprintFormat 開いた時に残した配備の設定の指紋の正規形の版（持たない開放単位は null）
     * @param configFingerprint 開いた時に残した配備の設定の指紋（持たない開放単位は null）
     */
    public record UnitView(EnablementState state, int version, Instant unverifiableSince, String closedReason,
                           String configFingerprintFormat, String configFingerprint) {

        /** 指紋を持たない開放単位。 */
        public UnitView(EnablementState state, int version, Instant unverifiableSince, String closedReason) {
            this(state, version, unverifiableSince, closedReason, null, null);
        }

        static UnitView closed() {
            return new UnitView(EnablementState.CLOSED, -1, null, null);
        }

        /** 再起動待ち（NF05）。 */
        public boolean restartPending() {
            return state == EnablementState.OPEN_PENDING_RESTART;
        }
    }
}
