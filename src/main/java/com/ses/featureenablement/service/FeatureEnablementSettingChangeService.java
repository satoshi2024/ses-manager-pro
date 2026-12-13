package com.ses.featureenablement.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.entity.FeatureEnablementSetting;
import com.ses.entity.FeatureEnablementState;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureOpenFingerprint;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.state.EnablementState;
import com.ses.featureenablement.state.FeatureEnablementStateSource;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.FeatureEnablementSettingMapper;
import com.ses.mapper.FeatureEnablementStateMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 画面で変える設定の変更と読取り（ENT-FE-C1。requirements §2 の D-14、FE-RQ-010）。管理者1名で変える。
 *
 * <ul>
 *   <li>行為者は有効な管理者（{@link FeatureEnablementActorPolicy}。NF07 の設定は privacy-admin）。総スイッチが閉なら 409。</li>
 *   <li>値の形は {@link FeatureEnablementSettingRules}（形が違えば 400）。今の値と同じ値は 409。確認の印が無ければ 400。</li>
 *   <li>世代の行を lock し、設定の行の版が画面の見せた版（行が無ければ {@code -1}）と同じ時だけ書く（違えば 409）。</li>
 *   <li>開いている間は未設定にできない設定（NF06 の名単）を、開いている間に空にする変更は 409（{@link
 *       FeatureEnablementSettingRules#requiredWhileOpen}）。</li>
 *   <li>変更の理由は必須（500 文字以内。個人名・連絡先を書かない案内を画面に出す）。変更前・変更後の値を履歴（{@code CHANGED} の
 *       {@code condition_summary}。JSON。1行に入らない名単は増減を {@code CHANGED_DETAIL} の行へ続ける）に、理由を履歴の
 *       {@code reason} に残し、監査（{@code FEATURE_SETTING_CHANGED} と
 *       {@code FEATURE_SETTING_REASON}。失敗すれば rollback）にも残して、全ての管理者へ通知する（log には入れない）。個人情報の機能の設定は、
 *       値と理由を個人情報の管理者だけに見せるため、監査には設定済みか否かと「理由は履歴の行にある」の印だけ、通知には設定の名前だけを書く。</li>
 *   <li>DB の源で開閉している時だけ変えられる（property の源では、書いても動きは変わらないため 409）。</li>
 * </ul>
 */
@Service
public class FeatureEnablementSettingChangeService {

    /** 監査の値の長さの上限（{@code t_audit_log.before_state}・{@code after_state} は VARCHAR(255)。超える値は SHA-256 を書く）。 */
    static final int AUDIT_VALUE_MAX = 120;
    /** 1行に入らない変更の履歴の続き（{@code CHANGED} と同じ操作の行）。 */
    static final String EVENT_CHANGED_DETAIL = "CHANGED_DETAIL";
    /** 通知に出す値・理由の長さの上限（{@code t_notification.message} は VARCHAR(500)。全文は履歴）。 */
    static final int NOTICE_VALUE_MAX = 80;
    static final int NOTICE_REASON_MAX = 100;

    /** 通知に出す日時の形（日本時間）。 */
    private static final DateTimeFormatter NOTICE_DATETIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm");
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");

    private final FeatureEnablementWriteSupport write;
    private final FeatureEnablementActorPolicy actorPolicy;
    private final FeatureEnablementSettingMapper settingMapper;
    private final FeatureEnablementStateMapper stateMapper;
    private final FeatureEnablementTenant tenant;
    private final FeatureEnablementProperties properties;
    private final FeatureEnablementStateSource stateSource;
    private final FeatureEnablementCatalog catalog;
    private final FeatureEnablementActorNames actorNames;

    public FeatureEnablementSettingChangeService(FeatureEnablementWriteSupport write,
                                                 FeatureEnablementActorPolicy actorPolicy,
                                                 FeatureEnablementSettingMapper settingMapper,
                                                 FeatureEnablementStateMapper stateMapper,
                                                 FeatureEnablementTenant tenant, FeatureEnablementProperties properties,
                                                 FeatureEnablementStateSource stateSource,
                                                 FeatureEnablementCatalog catalog,
                                                 FeatureEnablementActorNames actorNames) {
        this.write = write;
        this.actorPolicy = actorPolicy;
        this.settingMapper = settingMapper;
        this.stateMapper = stateMapper;
        this.tenant = tenant;
        this.properties = properties;
        this.stateSource = stateSource;
        this.catalog = catalog;
        this.actorNames = actorNames;
    }

    /**
     * 画面「設定」tab の1行（値は秘密ではない）。{@code version} は行が無ければ {@code -1}。{@code effective} は変えた設定が判定に効く源か
     * （{@code source=database} のとき {@code true}。{@code source=properties}（dev の既定）では変えても portal は property の値のまま。
     * review rb-fe-b-656d71b8 の P3-5・FE-E02）。{@code kind} は値の種類（{@link FeatureEnablementSettingRules.Kind}）。{@code set} は設定済みか、
     * {@code restricted} は個人情報の機能の設定のため値を出さないか（個人情報の管理者だけが値を見て変えられる。ENT-FE-C3）。
     * {@code changedByName} は最後に変えた管理者の表示名（#384。同じ tenant に見つからなければ null で、画面は不明と出す）、
     * {@code changedByDeleted} はその利用者が削除済みか。
     */
    public record SettingView(String key, String kind, String value, int version, Long changedBy, LocalDateTime changedAt,
                              String unitKey, boolean effective, boolean set, boolean restricted,
                              String changedByName, boolean changedByDeleted) {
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
        boolean privacyAdmin = actorPolicy.isPrivacyAdmin(actor);
        Map<Long, FeatureEnablementActorNames.ActorName> names = actorNames.resolve(tenant.tenantId(),
                rows.values().stream().map(FeatureEnablementSetting::getChangedBy).toList());
        for (String key : FeatureEnablementSettingRules.keys()) {
            FeatureEnablementSetting row = rows.get(key);
            views.add(view(key, row, !privacyAdmin && privacySetting(key),
                    row == null ? null : names.get(row.getChangedBy())));
        }
        return List.copyOf(views);
    }

    /** 変える前の確認（状態を変えない。値の形が違えば 400、同じ値は 409）。 */
    public ChangePreview preview(String settingKey, String value, FeatureEnablementActor actor) {
        FeatureEnablementActor checked = actorPolicy.requireActiveAdministrator(actor == null ? null : actor.userId());
        FeatureEnablementSettingRules.requireChangeable(settingKey);
        Feature unit = FeatureEnablementSettingRules.unitOf(settingKey);
        actorPolicy.requirePrivacyAdminIfRequired(catalog.unit(unit).privacyUnit(), checked);
        requireDatabaseSource();
        String after = FeatureEnablementSettingRules.normalize(settingKey, value);
        FeatureEnablementSetting row = settingMapper.selectByTenant(tenant.tenantId()).stream()
                .filter(setting -> settingKey.equals(setting.getSettingKey())).findFirst().orElse(null);
        String before = row == null ? null : row.getSettingValue();
        FeatureEnablementSettingRules.Direction direction = requireDifferent(settingKey, before, after);
        FeatureEnablementState state = stateMapper.selectByKey(tenant.tenantId(), unit.name());
        requireValueWhileOpen(settingKey, after, state != null && EnablementState.of(state.getState()).openLike());
        return new ChangePreview(settingKey, unit.name(), version(row), before, after, direction.name());
    }

    /**
     * 設定を変える（値は null・空で未設定へ戻す）。
     *
     * @param expectedVersion 画面が見せた設定の版（行が無ければ {@code -1}）
     * @param reason          変える理由（必須。500 文字以内。個人名・連絡先を書かない）
     * @param acknowledged    変更前・変更後の値を確かめた印（必須）
     */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public SettingView change(String settingKey, String value, int expectedVersion, String reason, boolean acknowledged,
                              FeatureEnablementActor actor) {
        FeatureEnablementActor checked = actorPolicy.requireActiveAdministrator(actor == null ? null : actor.userId());
        FeatureEnablementSettingRules.requireChangeable(settingKey);
        Feature unit = FeatureEnablementSettingRules.unitOf(settingKey);
        actorPolicy.requirePrivacyAdminIfRequired(catalog.unit(unit).privacyUnit(), checked);
        requireDatabaseSource();
        String after = FeatureEnablementSettingRules.normalize(settingKey, value);
        String reasonText = FeatureEnablementText.requiredReason(reason);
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
        requireDifferent(settingKey, before, after);
        requireValueWhileOpen(settingKey, after, context.reread().unit(unit).state().openLike());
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
        List<String> details = eventDetails(before, after);
        for (int i = 0; i < details.size(); i++) {
            write.event(context, "SETTING", settingKey, row.getId(), i == 0 ? "CHANGED" : EVENT_CHANGED_DETAIL, null, null, null,
                    details.get(i), i == 0 ? reasonText : null);
        }
        boolean privacy = privacySetting(settingKey);
        write.audit(context, "FEATURE_SETTING_CHANGED", row.getId(), auditState(settingKey, before, privacy),
                auditState(settingKey, after, privacy));
        write.auditReason(context, "FEATURE_SETTING_REASON", row.getId(), unit, "setting", settingKey, reasonText);
        context.markChanged(unit);
        write.finish(context);
        Object label = FeatureEnablementNotifier.text("featureEnablement.setting.label." + settingKey);
        // 通知は全ての管理者に届くため、個人情報の機能の設定は値と理由を入れない（個人情報の管理者が画面の履歴で確かめる）
        write.notifier().notifyAdministrators(privacy ? "settingChangedPrivate" : "settingChanged", privacy ? new Object[]{label}
                        : new Object[]{label, noticeValue(settingKey, before), noticeValue(settingKey, after),
                        shorten(FeatureEnablementText.singleLine(reasonText), NOTICE_REASON_MAX)},
                "FEATURE_ENABLEMENT:SETTING_CHANGED:" + settingKey + ":" + context.correlationId());
        return view(settingKey, row, false, actorNames.resolve(context.tenantId(), row.getChangedBy()));
    }

    // ---------------------------------------------------------------- helper

    private SettingView view(String key, FeatureEnablementSetting row, boolean restricted,
                             FeatureEnablementActorNames.ActorName changedBy) {
        String value = row == null ? null : row.getSettingValue();
        return new SettingView(key, FeatureEnablementSettingRules.kind(key).name(), restricted ? null : value, version(row),
                row == null ? null : row.getChangedBy(), row == null ? null : row.getChangedAt(),
                FeatureEnablementSettingRules.unitOf(key).name(), stateSource != null && stateSource.database(),
                value != null && !value.isBlank(), restricted,
                changedBy == null ? null : changedBy.name(), changedBy != null && changedBy.deleted());
    }

    /** 個人情報の機能の設定か（値は個人情報の管理者だけに見せる）。 */
    private boolean privacySetting(String key) {
        return catalog.unit(FeatureEnablementSettingRules.unitOf(key)).privacyUnit();
    }

    private static int version(FeatureEnablementSetting row) {
        return row == null || row.getVersion() == null ? FeatureEnablementServiceImpl.VERSION_NONE : row.getVersion();
    }

    private static FeatureEnablementSettingRules.Direction requireDifferent(String key, String before,
                                                                             String after) {
        FeatureEnablementSettingRules.Direction direction = FeatureEnablementSettingRules.direction(key, before, after);
        if (direction == FeatureEnablementSettingRules.Direction.SAME) {
            throw BusinessException.of(409, "error.featureEnablement.settingUnchanged");
        }
        return direction;
    }

    /** 開いている間は未設定にできない設定を、開いている間に空にする変更は 409。 */
    private static void requireValueWhileOpen(String key, String after, boolean open) {
        if (after == null && open && FeatureEnablementSettingRules.requiredWhileOpen(key)) {
            throw BusinessException.of(409, "error.featureEnablement.settingRequiredWhileOpen");
        }
    }

    /** 通知に出す値（日時は日本時間の読める形、名単は件数を添え、長い値は先頭だけ。全文は履歴）。 */
    private static Object noticeValue(String key, String value) {
        if (value == null || value.isBlank()) {
            return FeatureEnablementNotifier.text("featureEnablement.setting.unsetShort");
        }
        if (FeatureEnablementSettingRules.kind(key) == FeatureEnablementSettingRules.Kind.CODE_LIST) {
            Set<String> codes = FeatureEnablementSettingRules.codes(value);
            return shorten(String.join(", ", codes), NOTICE_VALUE_MAX) + " (" + codes.size() + ")";
        }
        OffsetDateTime since = FeatureEnablementSettingRules.parse(value.trim());
        return since == null ? shorten(value, NOTICE_VALUE_MAX)
                : FeatureEnablementNotifier.text("featureEnablement.setting.jst",
                        NOTICE_DATETIME.format(since.atZoneSameInstant(JST)));
    }

    private static String shorten(String text, int max) {
        return text.codePointCount(0, text.length()) <= max ? text
                : text.substring(0, text.offsetByCodePoints(0, max)) + "…";
    }

    /**
     * 履歴の本文（JSON。1行以上。理由は {@code reason} の列）。変更前・変更後の値が1行に入ればその2つ、入らない長い名単は、増えた code と
     * 減った code を何番目かの付いた行に分ける（{@link FeatureEnablementEventDetail}）。値の要約（SHA-256・件数）にしないため、今の値と履歴を
     * 順にたどれば、どの時点の名単も復元できる。
     */
    static List<String> eventDetails(String before, String after) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("before", before);
        detail.put("after", after);
        String json = FeatureEnablementEventDetail.json(detail);
        if (json.length() <= FeatureEnablementEventDetail.MAX) {
            return List.of(json);
        }
        Set<String> from = FeatureEnablementSettingRules.codes(before);
        Set<String> to = FeatureEnablementSettingRules.codes(after);
        return FeatureEnablementEventDetail.codes(to.stream().filter(code -> !from.contains(code)).toList(),
                from.stream().filter(code -> !to.contains(code)).toList());
    }

    /**
     * 監査の本文。個人情報の機能の設定は、監査の一覧を全ての管理者が読めるため、設定済みか否かだけを書く（値の全文は履歴の行）。
     */
    static String auditState(String settingKey, String value, boolean privacy) {
        return privacy ? "{\"setting\":\"" + settingKey + "\",\"set\":" + (value != null && !value.isBlank()) + "}"
                : auditState(settingKey, value);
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

    private void requireDatabaseSource() {
        if (stateSource == null || !stateSource.database()) {
            throw BusinessException.of(409, "error.featureEnablement.notDatabaseManaged");
        }
    }

    private static void requireActor(FeatureEnablementActor actor) {
        if (actor == null) {
            throw BusinessException.of(403, FeatureEnablementActorPolicy.ACTOR_NOT_ALLOWED);
        }
    }
}
