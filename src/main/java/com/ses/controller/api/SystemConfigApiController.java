package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.entity.SystemConfig;
import com.ses.service.SystemConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Set;

/**
 * システム設定API（管理者のみ。SecurityConfigで /api/system-configs/** を hasRole("管理者") に制限）。
 */
@RestController
@RequestMapping("/api/system-configs")
@RequiredArgsConstructor
@org.springframework.security.access.prepost.PreAuthorize("hasRole('管理者')")
public class SystemConfigApiController {

    /** マスキング表示対象キー（Webhook URLは漏洩すると第三者が投稿可能になる機微情報のため） */
    private static final Set<String> MASKED_KEYS = Set.of("notification.webhook-url");

    /** マスキング済みであることを示すプレースホルダー値。 */
    private static final String MASK_PLACEHOLDER = "********";

    /**
     * システム管理キー（画面からの直接編集・閲覧を禁止するキー）。
     * 本番初回bootstrapの完了marker（{@code ProductionBootstrapCompletionLatch}）も含める。一覧に出すと、画面の保存が
     * 全行を送り返すため未知keyとして保存全体が失敗する上、markerを画面から書き換える経路になる。
     */
    private static final Set<String> SYSTEM_MANAGED_KEYS = Set.of("closing.confirmed-months",
            "attendance.sync.freee.cursor", "attendance.sync.last-result",
            "attendance.discrepancy.confirmed", com.ses.config.ProductionBootstrapCompletionLatch.CONFIG_KEY,
            // 削除した Integration Hub の outbound barrier の行（既存の DB に残っていても画面に出さない）
            "integration.hub.outbound.runtime.v1");

    /** 法人別cursor等、動的システム管理キーのprefix（R5-P2-03） */
    private static final String SYSTEM_MANAGED_PREFIX = "attendance.sync.freee.cursor.le.";

    /** 月別の運用状態JSON（会計照合の無視リスト）。一覧に出すと全行一括保存が未知キー400で全体失敗する（#430） */
    private static final String SYSTEM_MANAGED_IGNORE_PREFIX = "accounting.reconciliation.ignore.";

    private boolean isSystemManagedKey(String key) {
        return SYSTEM_MANAGED_KEYS.contains(key) || key.startsWith(SYSTEM_MANAGED_PREFIX)
                || key.startsWith(SYSTEM_MANAGED_IGNORE_PREFIX);
    }

    /**
     * どこからも読まれていない旧キー（#230）。変更しても動作に効かないため一覧に出さない。
     * 書込み側は SystemConfigServiceImpl の SCHEMAS からも外してあり、未知キーとして拒否される。
     */
    private static final Set<String> LEGACY_UNUSED_KEYS = Set.of(
            "ai_enabled", "company_name", "company_email",
            "default_settlement_min", "default_settlement_max",
            // #1025: クーリングは compliance.cooling-period-months（月）へ移行。旧・日数キーは一覧から外す。
            "compliance.cooling-period-days");

    private final SystemConfigService systemConfigService;

    /** 全設定一覧（機微情報はマスキングして返す） */
    @GetMapping
    public ApiResult<List<SystemConfig>> list() {
        List<SystemConfig> configs = systemConfigService.all();
        configs.removeIf(c -> isSystemManagedKey(c.getConfigKey()) || LEGACY_UNUSED_KEYS.contains(c.getConfigKey()));

        for (SystemConfig c : configs) {
            c.setInputRule(systemConfigService.inputRule(c.getConfigKey()));
            if (MASKED_KEYS.contains(c.getConfigKey())) {
                // 値は伏せたまま、開いた時の値を表すfingerprintだけを渡す。画面は保存時に
                // 送り返し、別の管理者が先に変えていればサーバーが409で断る（低2）。
                // 未設定（空）でもfingerprintを渡し、未設定として開いた画面からの
                // 保存が先行設定を上書きしないようにする。
                c.setValueFingerprint(SystemConfigService.maskedValueFingerprint(c.getConfigValue()));
                if (StringUtils.hasText(c.getConfigValue())) {
                    c.setConfigValue(MASK_PLACEHOLDER);
                }
            }
        }
        return ApiResult.success(configs);
    }

    @PutMapping
    public ApiResult<Boolean> update(@RequestBody List<SystemConfig> configs) {
        systemConfigService.updateAll(configs);
        return ApiResult.success(Boolean.TRUE);
    }
}
