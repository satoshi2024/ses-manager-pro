package com.ses.featureenablement.evaluation;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.config.feature.Feature;
import com.ses.entity.FeatureEnablementState;
import com.ses.featureenablement.service.FeatureEnablementWriteSupport;
import com.ses.featureenablement.state.EnablementState;
import com.ses.mapper.FeatureEnablementStateMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;

/**
 * 継続評価の書込み（feature-enablement-console design §7.4。それぞれ1つの transaction で、世代の行を最初に lock する）。
 * 全て system の行為者（定期は {@code system:feature-enablement/scheduler}、起動時は {@code …/startup}）。
 */
@Service
public class FeatureEnablementEvaluationWriter {

    private final FeatureEnablementWriteSupport write;
    private final FeatureEnablementStateMapper stateMapper;

    public FeatureEnablementEvaluationWriter(FeatureEnablementWriteSupport write,
                                             FeatureEnablementStateMapper stateMapper) {
        this.write = write;
        this.stateMapper = stateMapper;
    }

    /**
     * 評価できない状態の始まりを書く（既に書いてあれば変えない）。
     *
     * @return 書いてある始まりの時刻（開いていなければ null）
     */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public LocalDateTime markUnverifiable(Feature feature, String reasonCode, boolean startup, LocalDateTime startedAt) {
        FeatureEnablementWriteSupport.WriteContext context = write.begin(actor(startup));
        FeatureEnablementState row = write.lockState(context, feature);
        if (row == null || !EnablementState.of(row.getState()).openLike()) {
            write.finish(context);
            return null;
        }
        if (row.getUnverifiableSince() != null) {
            write.finish(context);
            return row.getUnverifiableSince();
        }
        // DB に書けなかった間の始まり（memory）があれば、それを始まりにする（書けるまでの時間で自動閉鎖を遅らせない。P3-9）
        LocalDateTime since = startedAt != null && startedAt.isBefore(context.now()) ? startedAt : context.now();
        UpdateWrapper<FeatureEnablementState> update = new UpdateWrapper<>();
        update.eq("id", row.getId()).eq("version", row.getVersion())
                .set("unverifiable_since", since).set("unverifiable_reason", truncate(reasonCode))
                .set("version", row.getVersion() + 1).set("updated_at", context.now());
        if (stateMapper.update(null, update) != 1) {
            throw new IllegalStateException("評価できない状態の始まりを書けません");
        }
        write.event(context, "FEATURE", feature.name(), row.getId(), "EVALUATION_UNVERIFIABLE", row.getState(),
                row.getState(), truncate(reasonCode), null);
        write.audit(context, "FEATURE_EVALUATION_UNVERIFIABLE", row.getId(), null,
                "{\"feature\":\"" + feature.name() + "\",\"reason\":\"" + truncate(reasonCode) + "\"}");
        context.markChanged(feature);
        write.finish(context);
        return since;
    }

    /** 評価できない状態の始まりを消す（回復）。消したら true。 */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public boolean clearUnverifiable(Feature feature, boolean startup) {
        FeatureEnablementWriteSupport.WriteContext context = write.begin(actor(startup));
        FeatureEnablementState row = write.lockState(context, feature);
        if (row == null || row.getUnverifiableSince() == null) {
            write.finish(context);
            return false;
        }
        UpdateWrapper<FeatureEnablementState> update = new UpdateWrapper<>();
        update.eq("id", row.getId()).eq("version", row.getVersion())
                .set("unverifiable_since", null).set("unverifiable_reason", null)
                .set("version", row.getVersion() + 1).set("updated_at", context.now());
        if (stateMapper.update(null, update) != 1) {
            throw new IllegalStateException("評価できない状態の始まりを消せません");
        }
        write.event(context, "FEATURE", feature.name(), row.getId(), "EVALUATION_RECOVERED", row.getState(),
                row.getState(), row.getUnverifiableReason(), null);
        write.audit(context, "FEATURE_EVALUATION_RECOVERED", row.getId(), null,
                "{\"feature\":\"" + feature.name() + "\"}");
        context.markChanged(feature);
        write.finish(context);
        return true;
    }

    /**
     * 開放の時だけの条件の期限の接近・喪失を監査に残す（閉鎖の根拠にしない。design §7.4）。
     *
     * @param auditCode {@code FEATURE_OPEN_CONDITION_EXPIRING}・{@code FEATURE_OPEN_CONDITION_LOST}・{@code FEATURE_OPEN_CONDITION_UNVERIFIABLE}
     */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void recordOpenConditionWarning(Feature feature, String checkCode, String auditCode) {
        FeatureEnablementWriteSupport.WriteContext context = write.begin(FeatureEnablementWriteSupport.Actor.scheduler());
        write.audit(context, auditCode, null, null,
                "{\"feature\":\"" + feature.name() + "\",\"check\":\"" + truncate(checkCode) + "\"}");
        write.finish(context);
    }

    /** 総スイッチが閉じていたため開放単位を閉じたことを監査に残す（閉じた回だけ。design §11.4）。 */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void recordMasterClosed(java.util.List<String> closedFeatures, boolean startup) {
        FeatureEnablementWriteSupport.WriteContext context = write.begin(actor(startup));
        write.audit(context, "FEATURE_MASTER_CLOSED", null, null,
                "{\"features\":\"" + String.join(",", closedFeatures) + "\"}");
        write.finish(context);
    }

    /** 副入口の成否の変化を履歴に残す（副入口は DB の状態を持たない。design §7.4）。 */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void recordSubgateChange(String subgateCode, boolean open) {
        FeatureEnablementWriteSupport.WriteContext context = write.begin(FeatureEnablementWriteSupport.Actor.scheduler());
        String event = open ? "SUBGATE_OPENED" : "SUBGATE_CLOSED";
        write.event(context, "SUBGATE", subgateCode, null, event, open ? "CLOSED" : "OPEN", open ? "OPEN" : "CLOSED",
                null, null);
        write.audit(context, "FEATURE_" + event, null, null, "{\"subgate\":\"" + subgateCode + "\"}");
        write.finish(context);
    }

    /** 書いた始まりの時刻を Instant にする（JVM の時刻帯で書いた行の時刻）。 */
    static Instant toInstant(LocalDateTime rowTimestamp) {
        return rowTimestamp == null ? null : rowTimestamp.atZone(java.time.ZoneId.systemDefault()).toInstant();
    }

    private static FeatureEnablementWriteSupport.Actor actor(boolean startup) {
        return startup ? FeatureEnablementWriteSupport.Actor.startupSystem()
                : FeatureEnablementWriteSupport.Actor.scheduler();
    }

    private static String truncate(String code) {
        return code == null || code.length() <= 64 ? code : code.substring(0, 64);
    }
}
