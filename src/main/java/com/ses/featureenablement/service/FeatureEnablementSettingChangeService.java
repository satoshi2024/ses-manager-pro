package com.ses.featureenablement.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.entity.FeatureEnablementSetting;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureOpenFingerprint;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.state.FeatureEnablementStateSource;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.FeatureEnablementSettingMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 画面で変える設定の変更と読取り（ENT-FE-C1。requirements §2 の D-14、FE-RQ-010）。管理者1名で変える。
 *
 * <ul>
 *   <li>行為者は有効な管理者（{@link FeatureEnablementActorPolicy}。NF07 の設定は privacy-admin）。総スイッチが閉なら 409。</li>
 *   <li>値の形は {@link FeatureEnablementSettingRules}（形が違えば 400）。今の値と同じ値は 409。確認の印が無ければ 400。</li>
 *   <li>世代の行を lock し、設定の行の版が画面の見せた版（行が無ければ {@code -1}）と同じ時だけ書く（違えば 409）。</li>
 *   <li>変更前・変更後の値を履歴（{@code CHANGED}）・監査（{@code FEATURE_SETTING_CHANGED}。失敗すれば rollback）に残し、全ての管理者へ
 *       通知する（値は秘密ではない）。</li>
 * </ul>
 */
@Service
public class FeatureEnablementSettingChangeService {

    /** 監査の値の長さの上限（{@code t_audit_log.before_state}・{@code after_state} は VARCHAR(255)。超える値は SHA-256 を書く）。 */
    static final int AUDIT_VALUE_MAX = 120;

    private final FeatureEnablementWriteSupport write;
    private final FeatureEnablementActorPolicy actorPolicy;
    private final FeatureEnablementSettingMapper settingMapper;
    private final FeatureEnablementTenant tenant;
    private final FeatureEnablementProperties properties;
    private final FeatureEnablementStateSource stateSource;
    private final FeatureEnablementCatalog catalog;

    public FeatureEnablementSettingChangeService(FeatureEnablementWriteSupport write,
                                                 FeatureEnablementActorPolicy actorPolicy,
                                                 FeatureEnablementSettingMapper settingMapper,
                                                 FeatureEnablementTenant tenant, FeatureEnablementProperties properties,
                                                 FeatureEnablementStateSource stateSource,
                                                 FeatureEnablementCatalog catalog) {
        this.write = write;
        this.actorPolicy = actorPolicy;
        this.settingMapper = settingMapper;
        this.tenant = tenant;
        this.properties = properties;
        this.stateSource = stateSource;
        this.catalog = catalog;
    }

    /**
     * 画面「設定」tab の1行（値は秘密ではない）。{@code version} は行が無ければ {@code -1}。{@code effective} は変えた設定が判定に効く源か
     * （{@code source=database} のとき {@code true}。{@code source=properties}（dev の既定）では変えても portal は property の値のまま。
     * review rb-fe-b-656d71b8 の P3-5・FE-E02）。
     */
    public record SettingView(String key, String value, int version, Long changedBy, LocalDateTime changedAt,
                              String unitKey, boolean effective) {
    }

    /** 変える前の確認（正規化した値・変更前の値・向き）。 */
    public record ChangePreview(String key, String unitKey, int version, String before, String after, String direction) {
    }

    /** 設定の一覧（変えられる設定の全て。key の昇順）。 */
    public List<SettingView> settings(FeatureEnablementActor actor) {
        requireActor(actor);
        Map<String, FeatureEnablementSetting> rows = settingMapper.selectByTenant(tenant.tenantId()).stream()
                .collect(Collectors.toMap(FeatureEnablementSetting::getSettingKey, Function.identity(), (a, b) -> a));
        List<SettingView> views = new ArrayList<>();
        for (String key : FeatureEnablementSettingRules.keys()) {
            views.add(view(key, rows.get(key)));
        }
        return List.copyOf(views);
    }

    /** 変える前の確認（状態を変えない。値の形が違えば 400、同じ値は 409）。 */
    public ChangePreview preview(String settingKey, String value, FeatureEnablementActor actor) {
        requireActor(actor);
        FeatureEnablementSettingRules.requireChangeable(settingKey);
        String after = FeatureEnablementSettingRules.normalize(value);
        FeatureEnablementSetting row = settingMapper.selectByTenant(tenant.tenantId()).stream()
                .filter(setting -> settingKey.equals(setting.getSettingKey())).findFirst().orElse(null);
        String before = row == null ? null : row.getSettingValue();
        FeatureEnablementSettingRules.Direction direction = requireDifferent(before, after);
        return new ChangePreview(settingKey, FeatureEnablementSettingRules.unitOf(settingKey).name(), version(row), before,
                after, direction.name());
    }

    /**
     * 設定を変える（値は null・空で未設定へ戻す）。
     *
     * @param expectedVersion 画面が見せた設定の版（行が無ければ {@code -1}）
     * @param acknowledged    変更前・変更後の値を確かめた印（必須）
     */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public SettingView change(String settingKey, String value, int expectedVersion, boolean acknowledged,
                              FeatureEnablementActor actor) {
        FeatureEnablementActor checked = actorPolicy.requireActiveAdministrator(actor == null ? null : actor.userId());
        FeatureEnablementSettingRules.requireChangeable(settingKey);
        Feature unit = FeatureEnablementSettingRules.unitOf(settingKey);
        actorPolicy.requirePrivacyAdminIfRequired(catalog.unit(unit).privacyUnit(), checked);
        String after = FeatureEnablementSettingRules.normalize(value);
        if (!acknowledged) {
            throw BusinessException.of(400, "error.featureEnablement.acknowledgementRequired");
        }
        if (properties == null || !properties.isAllowed()) {
            throw BusinessException.of(409, "error.featureEnablement.masterClosed");
        }

        FeatureEnablementWriteSupport.WriteContext context = write.begin(FeatureEnablementWriteSupport.Actor.of(checked));
        FeatureEnablementSetting row = settingMapper.selectByKeyForUpdate(context.tenantId(), settingKey);
        if (version(row) != expectedVersion) {
            throw BusinessException.of(409, "error.featureEnablement.contentChanged");
        }
        String before = row == null ? null : row.getSettingValue();
        requireDifferent(before, after);
        if (row == null) {
            FeatureEnablementSetting created = new FeatureEnablementSetting();
            created.setTenantId(context.tenantId());
            created.setSettingKey(settingKey);
            created.setSettingValue(after);
            created.setVersion(0);
            created.setChangedBy(checked.userId());
            created.setChangedAt(context.now());
            settingMapper.insert(created);
            row = created;
        } else {
            UpdateWrapper<FeatureEnablementSetting> update = new UpdateWrapper<>();
            update.eq("id", row.getId()).eq("version", row.getVersion())
                    .set("setting_value", after).set("version", row.getVersion() + 1)
                    .set("changed_by", checked.userId()).set("changed_at", context.now());
            if (settingMapper.update(null, update) != 1) {
                throw BusinessException.of(409, "error.featureEnablement.concurrentChange");
            }
            row.setSettingValue(after);
            row.setVersion(row.getVersion() + 1);
            row.setChangedBy(checked.userId());
            row.setChangedAt(context.now());
        }
        write.event(context, "SETTING", settingKey, row.getId(), "CHANGED", null, null, null,
                "before=" + shown(before) + ";after=" + shown(after));
        write.audit(context, "FEATURE_SETTING_CHANGED", row.getId(), auditState(settingKey, before),
                auditState(settingKey, after));
        context.markChanged(unit);
        write.finish(context);
        write.notifier().notifyAdministrators("settingChanged", new Object[]{
                        FeatureEnablementNotifier.text("featureEnablement.setting.label." + settingKey),
                        noticeValue(before), noticeValue(after)},
                "FEATURE_ENABLEMENT:SETTING_CHANGED:" + settingKey + ":" + context.correlationId(), List.of());
        return view(settingKey, row);
    }

    // ---------------------------------------------------------------- helper

    private SettingView view(String key, FeatureEnablementSetting row) {
        return new SettingView(key, row == null ? null : row.getSettingValue(), version(row),
                row == null ? null : row.getChangedBy(), row == null ? null : row.getChangedAt(),
                FeatureEnablementSettingRules.unitOf(key).name(), stateSource != null && stateSource.database());
    }

    private static int version(FeatureEnablementSetting row) {
        return row == null || row.getVersion() == null ? FeatureEnablementServiceImpl.VERSION_NONE : row.getVersion();
    }

    private static FeatureEnablementSettingRules.Direction requireDifferent(String before, String after) {
        FeatureEnablementSettingRules.Direction direction = FeatureEnablementSettingRules.direction(before, after);
        if (direction == FeatureEnablementSettingRules.Direction.SAME) {
            throw BusinessException.of(409, "error.featureEnablement.settingUnchanged");
        }
        return direction;
    }

    private static Object noticeValue(String value) {
        return value == null || value.isBlank() ? FeatureEnablementNotifier.text("featureEnablement.setting.unsetShort")
                : value;
    }

    private static String shown(String value) {
        return value == null ? "-" : value;
    }

    /** 監査の本文（設定の key と値。長い値は SHA-256。JSON の文字列として壊れない形にする）。 */
    static String auditState(String settingKey, String value) {
        if (value == null) {
            return "{\"setting\":\"" + settingKey + "\",\"value\":null}";
        }
        String escaped = value.replace("\\", "\\\\").replace("\"", "\\\"").replaceAll("\\p{Cntrl}", " ");
        String shown = escaped.length() > AUDIT_VALUE_MAX ? "sha256:" + FeatureOpenFingerprint.sha256(value) : escaped;
        return "{\"setting\":\"" + settingKey + "\",\"value\":\"" + shown + "\"}";
    }

    private static void requireActor(FeatureEnablementActor actor) {
        if (actor == null) {
            throw BusinessException.of(403, FeatureEnablementActorPolicy.ACTOR_NOT_ALLOWED);
        }
    }
}
