package com.ses.privacy.production.exportpackage;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ses.entity.FileSecurityMetadata;
import com.ses.entity.privacy.PrivacyExportPackage;
import com.ses.entity.privacy.PrivacyRequest;
import com.ses.mapper.privacy.PrivacyExportPackageMapper;
import com.ses.mapper.privacy.PrivacyRequestMapper;
import com.ses.service.AuditLogService;
import com.ses.service.FileStorageService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

/**
 * 撤去した DSAR の開示 package を期限の後に消す（全 tenant。1回 {@value #PURGE_BATCH} 件まで）。
 *
 * <p>DSAR の画面と流れは撤去したが、撤去の前に作られた package は本人の情報の副本のため、期限（{@code purge_after}）を超えて
 * 残さない。{@code purge_after} を過ぎた package と、終了状態の case の package を PURGED にして実体を消し、監査に記録する
 * （撤去前と同じ {@code NF07_DSAR_PACKAGE_PURGED}）。1件ずつ別の transaction で行い、失敗した package は次の回に回す。
 * package の行を持たない PRIVACY_EXPORT の file も {@value #ORPHAN_GRACE_HOURS} 時間の猶予の後に消す。
 */
@Slf4j
public class PrivacyExportPackagePurger {

    static final String PACKAGE_PURGED = "PURGED";
    /** 削除を監査に記録する username。 */
    static final String PURGE_USERNAME = "system";
    /** 1回の削除で扱う package の上限（残りは次の回）。 */
    static final int PURGE_BATCH = 200;
    static final String LOG_CODE_PURGE_FAILED = "NF07_DSAR_PACKAGE_PURGE_FAILED";
    /** package の行を持たない PRIVACY_EXPORT の file を削除した（件数だけ）。 */
    static final String LOG_CODE_ORPHAN_PURGED = "NF07_DSAR_PACKAGE_ORPHAN_FILE_PURGED";
    /** package の行を持たない file を孤児とみなすまでの猶予。 */
    static final int ORPHAN_GRACE_HOURS = 1;
    /** 撤去前の DSAR の監査と同じ method・uri・application code の形で記録する（監査の検索を変えないため）。 */
    static final String AUDIT_METHOD = "PRIV_DSAR";
    static final String AUDIT_URI = "/api/privacy/dsar#PACKAGE_PURGED";
    static final String AUDIT_CODE = "NF07_DSAR_PACKAGE_PURGED";
    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Tokyo");

    private final PrivacyExportPackageMapper packageMapper;
    private final PrivacyRequestMapper requestMapper;
    private final FileStorageService fileStorage;
    private final AuditLogService auditLogService;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public PrivacyExportPackagePurger(PrivacyExportPackageMapper packageMapper, PrivacyRequestMapper requestMapper,
                                      FileStorageService fileStorage, AuditLogService auditLogService,
                                      TransactionTemplate transactions, Clock clock) {
        this.packageMapper = Objects.requireNonNull(packageMapper, "packageMapper");
        this.requestMapper = Objects.requireNonNull(requestMapper, "requestMapper");
        this.fileStorage = Objects.requireNonNull(fileStorage, "fileStorage");
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    /** 期限を過ぎた package を消し、消した件数を返す。 */
    public int purgeDue(LocalDateTime now) {
        LocalDateTime at = now == null ? LocalDateTime.now(clock.withZone(BUSINESS_ZONE)) : now;
        List<PrivacyExportPackage> due = packageMapper.selectPurgeDue(at, PURGE_BATCH);
        int purged = 0;
        int failed = 0;
        for (PrivacyExportPackage target : due == null ? List.<PrivacyExportPackage>of() : due) {
            if (target == null || !StringUtils.hasText(target.getTenantId())) {
                continue;
            }
            try {
                Boolean done = AccountingTenantContextHolder.runWithTenant(target.getTenantId(), BUSINESS_ZONE,
                        () -> purgeOne(target, at));
                if (Boolean.TRUE.equals(done)) {
                    purged++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.warn("{}: DSARの開示packageを削除できません。次の回に再試行します: exceptionClass={}",
                        LOG_CODE_PURGE_FAILED, e.getClass().getSimpleName());
            }
        }
        int orphans = purgeOrphanFiles();
        if (purged > 0 || failed > 0) {
            log.info("[privacy-dsar] 開示packageを削除しました: purged={} failed={}", purged, failed);
        }
        if (orphans > 0) {
            log.warn("{}: packageの行を持たないDSAR開示packageの実体を削除しました: files={}", LOG_CODE_ORPHAN_PURGED, orphans);
        }
        return purged;
    }

    private int purgeOrphanFiles() {
        List<FileSecurityMetadata> orphans;
        try {
            orphans = packageMapper.selectOrphanFiles(orphanCreatedBefore(), PURGE_BATCH);
        } catch (RuntimeException e) {
            log.warn("{}: 行を持たない開示packageの実体を照会できません: exceptionClass={}", LOG_CODE_PURGE_FAILED,
                    e.getClass().getSimpleName());
            return 0;
        }
        int removed = 0;
        for (FileSecurityMetadata orphan : orphans == null ? List.<FileSecurityMetadata>of() : orphans) {
            if (orphan == null || !StringUtils.hasText(orphan.getTenantId()) || !StringUtils.hasText(orphan.getStoredName())) {
                continue;
            }
            try {
                AccountingTenantContextHolder.runWithTenant(orphan.getTenantId(), BUSINESS_ZONE,
                        () -> fileStorage.delete(orphan.getStoredName()));
                removed++;
            } catch (RuntimeException e) {
                log.warn("{}: 行を持たない開示packageの実体を消せません。次の回に再試行します: exceptionClass={}",
                        LOG_CODE_PURGE_FAILED, e.getClass().getSimpleName());
            }
        }
        return removed;
    }

    /**
     * 孤児とみなす metadata の作成日時の上限。{@code created_at} を書く {@code AutoFillMetaObjectHandler} と同じ時計から猶予を引く
     * （業務時刻帯や DB の時計では比べない。JVM が UTC なら猶予が負になり、保存直後の実体を消すため）。
     */
    LocalDateTime orphanCreatedBefore() {
        return com.ses.config.MyBatisPlusConfig.AutoFillMetaObjectHandler.rowTimestamp(clock)
                .minusHours(ORPHAN_GRACE_HOURS);
    }

    private Boolean purgeOne(PrivacyExportPackage target, LocalDateTime now) {
        return transactions.execute(status -> {
            if (markPurged(target, now.truncatedTo(ChronoUnit.MICROS)) != 1) {
                return false;
            }
            PrivacyRequest request = find(target.getTenantId(), target.getRequestId());
            String requestNo = request == null || request.getRequestNo() == null ? "unknown" : request.getRequestNo();
            auditLogService.recordRequired(PURGE_USERNAME, AUDIT_METHOD,
                    AUDIT_URI + "?requestNo=" + URLEncoder.encode(requestNo, StandardCharsets.UTF_8), 200, AUDIT_CODE, true);
            fileStorage.delete(target.getStoredName());
            return true;
        });
    }

    private int markPurged(PrivacyExportPackage target, LocalDateTime purgedAt) {
        return packageMapper.update(null, new LambdaUpdateWrapper<PrivacyExportPackage>()
                .eq(PrivacyExportPackage::getTenantId, target.getTenantId())
                .eq(PrivacyExportPackage::getId, target.getId())
                .eq(PrivacyExportPackage::getStatus, target.getStatus())
                .ne(PrivacyExportPackage::getStatus, PACKAGE_PURGED)
                .set(PrivacyExportPackage::getStatus, PACKAGE_PURGED)
                .set(PrivacyExportPackage::getPurgedAt, purgedAt));
    }

    private PrivacyRequest find(String tenantId, Long requestId) {
        if (requestId == null || requestId <= 0) {
            return null;
        }
        return requestMapper.selectOne(new LambdaQueryWrapper<PrivacyRequest>()
                .eq(PrivacyRequest::getTenantId, tenantId)
                .eq(PrivacyRequest::getId, requestId));
    }
}
