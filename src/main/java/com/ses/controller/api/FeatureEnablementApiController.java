package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.service.FeatureEnablementActor;
import com.ses.featureenablement.service.FeatureEnablementActorPolicy;
import com.ses.featureenablement.service.FeatureEnablementOpenCommand;
import com.ses.featureenablement.service.FeatureEnablementOpenPreviewService;
import com.ses.featureenablement.service.FeatureEnablementOpenResult;
import com.ses.featureenablement.service.FeatureEnablementQueryService;
import com.ses.featureenablement.service.FeatureEnablementService;
import com.ses.featureenablement.service.FeatureEnablementServiceImpl;
import com.ses.featureenablement.service.FeatureEnablementSettingChangeService;
import jakarta.servlet.http.HttpSession;
import org.springframework.context.MessageSource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

/**
 * 機能の開放の API（feature-enablement-console design §15.1・FE-RQ-011・012）。全て {@link ApiResult}。
 *
 * <ul>
 *   <li>管理者だけ: {@code SecurityConfig} が {@code hasRole("管理者")}、{@code MenuPermissionFilter} が {@code feature-enablement.*}
 *       （非管理者の group へ seed しない。{@code isAdminOnlyAction}）。行為者の細かな規則（OIDC＋IdP の MFA の保証、break-glass・bootstrap の
 *       session の拒否、有効な管理者の読直し、NF07 の privacy-admin）は {@link FeatureEnablementActorPolicy} と
 *       service が判定する。閲覧も同じ行為者の規則にする（J-13。条件は安全上の構成を表す）。</li>
 *   <li>開く操作（{@code POST /units/{key}/open}）は管理者1名で行う（ENT-FE-C1）。先に「内容の確認」（{@code .../open-preview}）で版と
 *       操作の指紋を受け取り、理由と確認の印を付けて送る。内容が変わった・条件が成り立たない時は、service の transaction の commit の後に
 *       409 にし、応答の {@code data} に種類と成り立たない条件を添える。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/feature-enablement")
public class FeatureEnablementApiController {

    private final FeatureEnablementActorPolicy actorPolicy;
    private final FeatureEnablementService service;
    private final FeatureEnablementQueryService query;
    private final FeatureEnablementSettingChangeService settingChanges;
    private final FeatureEnablementOpenPreviewService previews;
    private final MessageSource messageSource;

    public FeatureEnablementApiController(FeatureEnablementActorPolicy actorPolicy, FeatureEnablementService service,
                                          FeatureEnablementQueryService query,
                                          FeatureEnablementSettingChangeService settingChanges,
                                          FeatureEnablementOpenPreviewService previews,
                                          MessageSource messageSource) {
        this.actorPolicy = actorPolicy;
        this.service = service;
        this.query = query;
        this.settingChanges = settingChanges;
        this.previews = previews;
        this.messageSource = messageSource;
    }

    // ---------------------------------------------------------------- 要求の形

    /**
     * 開く操作（{@code expectedVersion} と {@code operationFingerprint} は「内容の確認」の応答の値。行の無い開放単位の版は {@code -1}。
     * {@code configurationAcknowledged} は「この内容で開く」の印で、接続の内容を出す開放単位だけ必須）。
     */
    public record OpenBody(Integer expectedVersion, String operationFingerprint, String reason, Boolean acknowledged,
                           Boolean configurationAcknowledged) {
    }

    /** 開いた結果（{@code state} が {@code OPEN_PENDING_RESTART} なら次の再起動で反映する）。 */
    public record Opened(String key, String state, int version) {
    }

    /** 開けなかった理由（409 の {@code data}。{@code conditions} は成り立たない条件、{@code reference} はシステムの管理担当に伝える番号）。 */
    public record OpenRejected(String kind, List<FeatureEnablementQueryService.CheckView> conditions, String reference) {
    }

    /** 閉鎖（版と理由の区分 {@code MANUAL_*}。{@code note} は自由記述の理由で任意、500文字以内）。 */
    public record CloseBody(Integer expectedVersion, String reason, String note) {
    }

    /** 設定の変更の確認（新しい値。null・空は未設定へ戻す）。 */
    public record SettingPreviewBody(String value) {
    }

    /** 設定の変更（{@code expectedVersion} は確認の応答の版。行が無ければ {@code -1}。理由は必須で500文字以内）。 */
    public record SettingChangeBody(Integer expectedVersion, String value, String reason, Boolean acknowledged) {
    }

    // ---------------------------------------------------------------- 開放単位

    @GetMapping("/units")
    public ApiResult<List<FeatureEnablementQueryService.UnitSummary>> units(Authentication authentication,
                                                                            HttpSession session) {
        return ApiResult.success(query.units(actor(authentication, session)));
    }

    @GetMapping("/units/{key}")
    public ApiResult<FeatureEnablementQueryService.UnitDetail> unit(@PathVariable String key,
                                                                    Authentication authentication, HttpSession session) {
        return ApiResult.success(query.unit(key, actor(authentication, session)));
    }

    /** その場で1件を評価する（状態を遷移させない。1分に1回まで）。 */
    @PostMapping("/units/{key}/evaluate")
    public ApiResult<FeatureEnablementQueryService.EvaluationView> evaluate(@PathVariable String key,
                                                                            Authentication authentication,
                                                                            HttpSession session) {
        return ApiResult.success(query.evaluate(key, actor(authentication, session)));
    }

    /** 開く前の「内容の確認」（状態を変えない。版と操作の指紋を返す）。 */
    @PostMapping("/units/{key}/open-preview")
    public ApiResult<FeatureEnablementOpenPreviewService.Preview> openPreview(@PathVariable String key,
                                                                             Authentication authentication,
                                                                             HttpSession session) {
        return ApiResult.success(previews.preview(feature(key), actor(authentication, session)));
    }

    /** 開く（管理者1名）。内容が変わった・条件が成り立たなければ 409（拒否の監査は commit 済み）。 */
    @PostMapping("/units/{key}/open")
    public ResponseEntity<ApiResult<Object>> open(@PathVariable String key, @RequestBody OpenBody body,
                                                  Authentication authentication, HttpSession session, Locale locale) {
        FeatureEnablementActor actor = actor(authentication, session);
        Feature feature = feature(key);
        FeatureEnablementOpenResult result = service.open(feature, new FeatureEnablementOpenCommand(
                rowVersion(body == null ? null : body.expectedVersion()), body.operationFingerprint(), body.reason(),
                Boolean.TRUE.equals(body.acknowledged()), Boolean.TRUE.equals(body.configurationAcknowledged())), actor);
        if (!result.opened()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiResult<>(HttpStatus.CONFLICT.value(),
                    messageSource.getMessage(result.outcome().messageKey(), null, locale),
                    new OpenRejected(result.outcome().name(),
                            result.failing().stream().map(FeatureEnablementQueryService::checkView).toList(),
                            result.reference())));
        }
        return ResponseEntity.ok(ApiResult.success(new Opened(feature.name(), result.state(), result.version())));
    }

    @PostMapping("/units/{key}/close")
    public ApiResult<Void> close(@PathVariable String key, @RequestBody CloseBody body, Authentication authentication,
                                 HttpSession session) {
        FeatureEnablementActor actor = actor(authentication, session);
        service.close(feature(key), rowVersion(body == null ? null : body.expectedVersion()), body.reason(), body.note(),
                actor);
        return ApiResult.success(null);
    }

    // ---------------------------------------------------------------- 設定

    /** 画面で変える設定（画面「設定」tab。今の値・変えた管理者・時刻）。 */
    @GetMapping("/settings")
    public ApiResult<List<FeatureEnablementSettingChangeService.SettingView>> settings(Authentication authentication,
                                                                                      HttpSession session) {
        return ApiResult.success(settingChanges.settings(actor(authentication, session)));
    }

    /** 変える前の確認（状態を変えない。変更前・変更後の値と向きを返す）。 */
    @PostMapping("/settings/{key}/preview")
    public ApiResult<FeatureEnablementSettingChangeService.ChangePreview> previewSetting(
            @PathVariable String key, @RequestBody SettingPreviewBody body, Authentication authentication,
            HttpSession session) {
        return ApiResult.success(settingChanges.preview(key, body == null ? null : body.value(),
                actor(authentication, session)));
    }

    /** 設定を変える（管理者1名）。 */
    @PutMapping("/settings/{key}")
    public ApiResult<FeatureEnablementSettingChangeService.SettingView> changeSetting(
            @PathVariable String key, @RequestBody SettingChangeBody body, Authentication authentication,
            HttpSession session) {
        FeatureEnablementActor actor = actor(authentication, session);
        return ApiResult.success(settingChanges.change(key, body == null ? null : body.value(),
                rowVersion(body == null ? null : body.expectedVersion()), body.reason(),
                Boolean.TRUE.equals(body.acknowledged()), actor));
    }

    // ---------------------------------------------------------------- 履歴・目録

    @GetMapping("/events")
    public ApiResult<FeatureEnablementQueryService.PageView<FeatureEnablementQueryService.EventView>> events(
            @RequestParam(defaultValue = "1") long page, @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) String subjectType, @RequestParam(required = false) String subjectKey,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            Authentication authentication, HttpSession session) {
        return ApiResult.success(query.events(page, size, subjectType, subjectKey, from, to,
                actor(authentication, session)));
    }

    @GetMapping("/catalog")
    public ApiResult<FeatureEnablementQueryService.CatalogView> catalog(Authentication authentication,
                                                                        HttpSession session) {
        return ApiResult.success(query.catalog(actor(authentication, session)));
    }

    // ---------------------------------------------------------------- helper

    private FeatureEnablementActor actor(Authentication authentication, HttpSession session) {
        return actorPolicy.resolve(authentication, session);
    }

    private static Feature feature(String key) {
        if (key == null) {
            throw BusinessException.of(404, "error.featureEnablement.unknownUnit");
        }
        try {
            return Feature.valueOf(key.trim());
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(404, "error.featureEnablement.unknownUnit");
        }
    }

    /** 行の版（行の無い開放単位・設定は {@code -1}。それ以外の負の値と欠落は 400）。 */
    private static int rowVersion(Integer version) {
        if (version == null || version < FeatureEnablementServiceImpl.VERSION_NONE) {
            throw BusinessException.of(400, "error.featureEnablement.previewRequired");
        }
        return version;
    }
}
