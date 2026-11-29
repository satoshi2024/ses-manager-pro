package com.ses.privacy.production;

import com.ses.config.MyBatisPlusConfig;
import com.ses.config.feature.Feature;
import com.ses.entity.FeatureEnablementState;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.state.EnablementState;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.FeatureEnablementGenerationMapper;
import com.ses.mapper.FeatureEnablementStateMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.util.List;
import java.util.Objects;

/**
 * 管理者の継続性 guard が、NF07 の開放状態を DB から読む部品（feature-enablement-console design §14。J-17。FE-C05・ENT-FE-C3）。
 *
 * <p>snapshot ではなく DB から読む（guard の transaction の中で最新を見るため）。開く操作は申請を経ずに1回で開くため（requirements §2 の
 * D-11）、開いているか（{@code openLike}）だけを見る。</p>
 *
 * <p>読む前に、機能の開放の世代の行を排他 lock する（開く・閉じる操作が最初に取る lock と同じ。行が無ければ作る）。privacy-admin を減らす
 * 操作と NF07 を開く操作は、この行で直列になる: 開く操作が先なら、減らす操作は commit を待ってから開いた状態を読み、2名未満にする変更を
 * 拒否する。減らす操作が先なら、開く操作は commit を待ってから減った人数を数え、開かない。lock を取らないと、互いの commit の前の状態
 * （閉じている・2名いる）を見て両方が通り、1名のまま開く。lock の順は sys_user の行 → 世代の行で、機能の開放の書込みは世代の行を持った
 * まま sys_user の行を lock しないため、deadlock しない。lock は呼出側の transaction の終わりまで持つ。transaction の外（起動時の検査と
 * 試験）では lock せずに読む。</p>
 */
@Component
public class PrivacyEnablementStateReader {

    /** 読んだ結果。 */
    public enum Result {
        /** NF07 保持・保全か DSAR が開いている（privacy-admin の人数を判定する）。 */
        ACTIVE,
        /** どちらも閉じている（判定しない）。 */
        INACTIVE,
        /** 表を読めない（guard は利用者の管理の変更を全て拒否する）。 */
        UNREADABLE,
        /** NF07 を DB の開放状態で管理していない（従来どおり常に判定する）。 */
        NOT_DATABASE_MANAGED
    }

    private final FeatureEnablementProperties properties;
    private final FeatureEnablementStateMapper stateMapper;
    private final FeatureEnablementGenerationMapper generationMapper;
    private final FeatureEnablementTenant tenant;
    private final Clock clock;

    public PrivacyEnablementStateReader(FeatureEnablementProperties properties, FeatureEnablementStateMapper stateMapper,
                                        FeatureEnablementGenerationMapper generationMapper, FeatureEnablementTenant tenant,
                                        Clock clock) {
        this.properties = properties;
        this.stateMapper = Objects.requireNonNull(stateMapper, "stateMapper");
        this.generationMapper = Objects.requireNonNull(generationMapper, "generationMapper");
        this.tenant = Objects.requireNonNull(tenant, "tenant");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** NF07 の開放状態を読む（transaction の中では世代の行を lock してから。lock・読取りに失敗したら {@link Result#UNREADABLE}）。 */
    public Result read() {
        if (properties == null || !properties.databaseSource()) {
            return Result.NOT_DATABASE_MANAGED;
        }
        String tenantId = tenant.tenantId();
        try {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                generationMapper.lockRow(tenantId, MyBatisPlusConfig.AutoFillMetaObjectHandler.rowTimestamp(clock));
            }
            List<FeatureEnablementState> states = stateMapper.selectByTenant(tenantId);
            if (states == null) {
                return Result.UNREADABLE;
            }
            for (FeatureEnablementState state : states) {
                if (state != null && isNf07(state.getFeatureKey()) && EnablementState.of(state.getState()).openLike()) {
                    return Result.ACTIVE;
                }
            }
            return Result.INACTIVE;
        } catch (RuntimeException e) {
            return Result.UNREADABLE;
        }
    }

    private static boolean isNf07(String featureKey) {
        return Feature.NF07_RETENTION.name().equals(featureKey) || Feature.NF07_DSAR.name().equals(featureKey);
    }
}
