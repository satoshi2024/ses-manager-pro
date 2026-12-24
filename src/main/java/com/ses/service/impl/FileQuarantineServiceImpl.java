package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.backup.quiesce.BackupWriteQuiescedException;
import com.ses.common.enums.FileKind;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.config.MyBatisPlusConfig;
import com.ses.dto.file.QuarantineRescanResult;
import com.ses.dto.file.QuarantineSummaryDto;
import com.ses.dto.file.QuarantineTargetsDto;
import com.ses.dto.file.QuarantinedFileDto;
import com.ses.entity.FileSecurityMetadata;
import com.ses.entity.SysUser;
import com.ses.mapper.FileSecurityMetadataMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AuditLogService;
import com.ses.service.FileQuarantineService;
import com.ses.service.FileStorageService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.FileScanResult;
import com.ses.service.security.impl.FileScopeValidationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * 隔離中の file の一覧と再検査。
 *
 * <p>検査（{@code FileStorageService.rescan}）は DB の transaction の外で1件ずつ行う（外部の検査の待ちの間、接続を占有しない）。
 * 検査の判定・公開の規則は {@code FileStorageService}、対象外の種別の拒否は {@code FileScopeValidationService} と
 * {@code FileStorageService} の規則をそのまま使い、ここでは緩めない。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FileQuarantineServiceImpl implements FileQuarantineService {

    static final String WAITING = "WAITING";
    static final String CHECKING = "CHECKING";
    static final String UNAVAILABLE = "UNAVAILABLE";
    static final String INFECTED = "INFECTED";
    static final String REJECTED = "REJECTED";
    static final String ENGINE_UNAVAILABLE = "ENGINE_UNAVAILABLE";
    static final String SCAN_ERROR = "SCAN_ERROR";
    private static final String CLEAN = "CLEAN";
    static final String NOT_RUN = "NOT_RUN";

    /** upload の検査が終わるまでの猶予。検査中の file を再検査すると、upload の側の公開の移動と競合する。 */
    static final int CHECKING_MINUTES = 10;
    private static final String PUBLISHED = "PUBLISHED";
    private static final String PENDING = "PENDING";
    /** 1回の要求の時間の上限。LB の idle timeout（60 秒）より十分短くする（越えた分は画面が続きを送る）。 */
    private static final long MAX_RESCAN_NANOS = TimeUnit.SECONDS.toNanos(20);
    private static final long MAX_PAGE_SIZE = 100L;
    private static final String AUDIT_METHOD = "FILE_SCAN";
    private static final String NOTIFICATION_TYPE = "FILE_RESCAN";

    private final FileSecurityMetadataMapper metadataMapper;
    private final SysUserMapper sysUserMapper;
    private final FileStorageService fileStorageService;
    private final FileScopeValidationService fileScopeValidationService;
    private final AuditLogService auditLogService;
    private final NotificationService notificationService;
    private final MessageSource messageSource;
    private final Clock clock;
    /** 経過時間の時計（試験で差し替える）。 */
    private LongSupplier nanoTime = System::nanoTime;

    @Override
    public QuarantineSummaryDto summary() {
        long total = metadataMapper.selectCount(quarantined());
        long rescannable = metadataMapper.selectCount(rescannable(quarantined()));
        long infected = metadataMapper.selectCount(quarantined().eq(FileSecurityMetadata::getScanStatus, INFECTED));
        return new QuarantineSummaryDto(total, rescannable, infected);
    }

    @Override
    public IPage<QuarantinedFileDto> page(long current, long size, String status, String fileKind) {
        LambdaQueryWrapper<FileSecurityMetadata> query = quarantined();
        if (StringUtils.hasText(status)) {
            applyStatus(query, status);
        }
        if (StringUtils.hasText(fileKind)) {
            query.eq(FileSecurityMetadata::getFileKind, fileKind);
        }
        query.orderByDesc(FileSecurityMetadata::getId);
        Page<FileSecurityMetadata> page = metadataMapper.selectPage(
                PageUtils.safePage(current, size, 20L, MAX_PAGE_SIZE), query);
        Map<Long, String> uploaders = uploaderNames(page.getRecords());
        Page<QuarantinedFileDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream().map(row -> toDto(row, uploaders)).toList());
        return result;
    }

    @Override
    public QuarantineTargetsDto targets() {
        long total = metadataMapper.selectCount(rescannable(quarantined()));
        List<Long> ids = metadataMapper.selectList(rescannable(quarantined())
                        .select(FileSecurityMetadata::getId)
                        // まだ検査していないものを先に、次に古い試みから（処理できない行が先頭に居続けないようにする）
                        .orderByAsc(FileSecurityMetadata::getScannedAt)
                        .orderByAsc(FileSecurityMetadata::getId)
                        .last("LIMIT " + MAX_TARGETS))
                .stream().map(FileSecurityMetadata::getId).toList();
        return new QuarantineTargetsDto(ids, Math.max(0, total - ids.size()));
    }

    @Override
    public List<QuarantineRescanResult> rescan(List<Long> ids) {
        Set<Long> requested = new LinkedHashSet<>(ids == null ? List.of() : ids);
        requested.remove(null);
        if (requested.isEmpty()) {
            throw BusinessException.of(400, "error.fileQuarantine.nothingSelected");
        }
        if (requested.size() > MAX_RESCAN) {
            throw BusinessException.of(400, "error.fileQuarantine.tooMany", MAX_RESCAN);
        }
        List<QuarantineRescanResult> results = new ArrayList<>();
        long started = nanoTime.getAsLong();
        boolean stopped = false;
        int scanErrors = 0;
        for (Long id : requested) {
            // 検査の engine が使えないと分かった後・error が続いた後と、時間の上限を過ぎた後は、残りを検査も監査もせずに返す（少なくとも
            // 1件は検査する）。
            if (stopped || (!results.isEmpty() && nanoTime.getAsLong() - started >= MAX_RESCAN_NANOS)) {
                results.add(new QuarantineRescanResult(id, NOT_RUN));
                continue;
            }
            String outcome = rescanOne(id);
            results.add(new QuarantineRescanResult(id, outcome));
            // error は1件ではその file の側かもしれない。判定が出れば engine は動いており、file の側の失敗はどちらとも言えない
            if (SCAN_ERROR.equals(outcome)) {
                scanErrors++;
            } else if (CLEAN.equals(outcome) || INFECTED.equals(outcome)) {
                scanErrors = 0;
            }
            stopped = ENGINE_UNAVAILABLE.equals(outcome) || scanErrors >= MAX_CONSECUTIVE_SCAN_ERRORS;
        }
        return results;
    }

    private String rescanOne(Long id) {
        FileSecurityMetadata metadata = metadataMapper.selectOne(quarantined().eq(FileSecurityMetadata::getId, id));
        if (metadata == null || !isRescannable(metadata)) {
            return "SKIPPED";
        }
        // 必須の監査。書けなければこの操作を止める（検査も公開もしない）。
        auditLogService.recordRequired(SecurityUtils.currentUsername(), AUDIT_METHOD, auditUri(id), 202,
                "FILE_RESCAN_REQUESTED", true);
        String outcome;
        try {
            // 汎用の経路で扱わない file（開示 package と、撤去した署名の文書の古い行）は、種別の絞込みに加えて保存名でも拒む。
            fileScopeValidationService.assertRescanAllowed(metadata.getStoredName());
            outcome = outcomeOf(fileStorageService.rescanWithResult(metadata.getStoredName()));
        } catch (BackupWriteQuiescedException e) {
            // backup の静止中は、残りも検査せずに要求ごと 503 で返す（既定の handler に任せる）。
            throw e;
        } catch (BusinessException e) {
            outcome = e.getCode() == 404 ? "MISSING"
                    : "error.file.rescanConflict".equals(e.getMessageKey()) ? "CONFLICT" : "FAILED";
            log.warn("隔離中の file を再検査できません: id={} httpCode={} messageKey={}", id, e.getCode(), e.getMessageKey());
        } catch (RuntimeException e) {
            outcome = "FAILED";
            log.warn("隔離中の file の再検査に失敗しました: id={} exceptionClass={}", id, e.getClass().getSimpleName());
        }
        if ("MISSING".equals(outcome) || "FAILED".equals(outcome)) {
            metadataMapper.markRescanAttempted(id, MyBatisPlusConfig.AutoFillMetaObjectHandler.rowTimestamp(clock),
                    "MISSING".equals(outcome) ? "file is missing" : "rescan failed");
        }
        boolean clean = "CLEAN".equals(outcome);
        auditLogService.record(SecurityUtils.currentUsername(), AUDIT_METHOD, auditUri(id), clean ? 200 : 409,
                clean ? "FILE_RESCAN_CLEAN" : "FILE_RESCAN_NOT_CLEAN", clean);
        notifyUploader(metadata, outcome);
        return outcome;
    }

    /**
     * 今回の検査の結果。検査できなかった理由が engine の側（接続の失敗・timeout・応答なし・設定なし）の時は、残りの検査を止める。
     * その file だけが検査できない時（大きさの超過など）は、残りを続ける。engine が error を返した時は、どちらの側か1件では決められないため
     * 続け、続いた時だけ止める。行の状態は見ない（感染の判定のある行は、検査できなくても感染のまま残る）。
     */
    private static String outcomeOf(FileScanResult result) {
        if (result.status() != FileScanResult.Status.UNAVAILABLE) {
            return result.status().name();
        }
        if (FileScanResult.isEngineReason(result.reason())) {
            return ENGINE_UNAVAILABLE;
        }
        return FileScanResult.REASON_SCAN_ERROR.equals(result.reason()) ? SCAN_ERROR : UNAVAILABLE;
    }

    /**
     * 上げた人へ結果を知らせる（安全と確認できた・ウイルスの疑い の時だけ。file の名前や中身は書かない）。検査できなかった間の upload は
     * 登録が完了していないため、もう一度上げてもらう。通知の失敗は再検査の結果に影響させない。
     */
    private void notifyUploader(FileSecurityMetadata metadata, String outcome) {
        boolean clean = "CLEAN".equals(outcome);
        Long uploader = metadata.getCreatedBy();
        if ((!clean && !INFECTED.equals(outcome)) || uploader == null) {
            return;
        }
        try {
            String prefix = clean ? "fileQuarantine.notice.clean" : "fileQuarantine.notice.infected";
            // #1225: menu_key=nullだと非管理者（上げた本人）から不可視だった。リンク先の画面の
            // menuを付け、要員は開けない要員一覧等ではなく本人のプロフィールへ寄せる。
            String link = com.ses.common.constant.NotificationLinks.fileUpload(metadata.getFileKind());
            String menuKey = switch (link) {
                case com.ses.common.constant.NotificationLinks.ENGINEER_LIST -> "engineer";
                case com.ses.common.constant.NotificationLinks.PROJECT_INGESTION -> "project-ingestion";
                case com.ses.common.constant.NotificationLinks.BP_AVAILABILITY_INGESTION -> "bp-availability-ingestion";
                default -> "dashboard";
            };
            SysUser uploaderUser = sysUserMapper.selectById(uploader);
            if (uploaderUser != null && "要員".equals(uploaderUser.getRole())) {
                link = com.ses.common.constant.NotificationLinks.MY_PROFILE;
                menuKey = "myProfile";
            }
            // #1230: 日本語で解決して保存せず、題名・本文ともkey形式で保存する。
                notificationService.publishToUser(uploader, NOTIFICATION_TYPE,
                        com.ses.service.notification.NotificationMessageText.keyForm(prefix + ".title"),
                        com.ses.service.notification.NotificationMessageText.keyForm(prefix + ".message"),
                    link, "file-rescan:" + metadata.getId() + ":" + outcome, menuKey);
        } catch (RuntimeException e) {
            log.warn("再検査の結果を上げた人へ通知できません: id={} exceptionClass={}", metadata.getId(),
                    e.getClass().getSimpleName());
        }
    }

    private String text(String key) {
        return messageSource.getMessage(key, null, Locale.JAPANESE);
    }

    private static String auditUri(Long id) {
        return "/api/file-quarantine/" + id + "/rescan";
    }

    // ---------------------------------------------------------------- 照会

    /** 設定 tenant の、公開されていない、汎用の経路で扱わない種別でない行（論理削除は既定で除かれる）。 */
    private LambdaQueryWrapper<FileSecurityMetadata> quarantined() {
        return new LambdaQueryWrapper<FileSecurityMetadata>()
                .eq(FileSecurityMetadata::getTenantId, AccountingTenantContextHolder.requireTenantContext())
                .ne(FileSecurityMetadata::getStorageState, PUBLISHED)
                .notIn(FileSecurityMetadata::getFileKind, dedicatedKinds());
    }

    /** 一覧と再検査で扱わない種別（{@link FileKind#genericPathRefusedNames()}。撤去した種別の古い行も出さない）。 */
    static List<String> dedicatedKinds() {
        return List.copyOf(new java.util.TreeSet<>(FileKind.genericPathRefusedNames()));
    }

    /** 再検査できる種別（既知の種別のうち、汎用の経路で扱わないものを除く）。 */
    static List<String> rescannableKinds() {
        return Arrays.stream(FileKind.values()).map(FileKind::name)
                .filter(name -> !FileKind.genericPathRefusedNames().contains(name)).toList();
    }

    /**
     * 「全件の再検査」の対象: 再検査できる種別の、検査できなかったものと、検査待ちのまま猶予を過ぎたもの。契約書の移行の登録
     * （{@code CONTRACT_DOCUMENT}。保存名に / を含み、隔離の directory に実体が無い）などの未知の種別は、再検査の経路が必ず拒むため
     * 対象にしない。
     */
    private LambdaQueryWrapper<FileSecurityMetadata> rescannable(LambdaQueryWrapper<FileSecurityMetadata> query) {
        return query.in(FileSecurityMetadata::getFileKind, rescannableKinds()).and(w -> w.eq(FileSecurityMetadata::getScanStatus, UNAVAILABLE)
                .or(inner -> inner.eq(FileSecurityMetadata::getScanStatus, PENDING)
                        .le(FileSecurityMetadata::getCreatedAt, checkingCutoff())));
    }

    private void applyStatus(LambdaQueryWrapper<FileSecurityMetadata> query, String status) {
        switch (status) {
            case WAITING -> query.eq(FileSecurityMetadata::getScanStatus, PENDING)
                    .le(FileSecurityMetadata::getCreatedAt, checkingCutoff());
            case CHECKING -> query.eq(FileSecurityMetadata::getScanStatus, PENDING)
                    .gt(FileSecurityMetadata::getCreatedAt, checkingCutoff());
            case UNAVAILABLE, INFECTED, REJECTED -> query.eq(FileSecurityMetadata::getScanStatus, status);
            default -> throw BusinessException.of(400, "error.fileQuarantine.statusInvalid");
        }
    }

    /** created_at は JVM の時刻帯で書かれるため、同じ時計で猶予を数える（DB の時刻と混ぜない）。 */
    private LocalDateTime checkingCutoff() {
        return MyBatisPlusConfig.AutoFillMetaObjectHandler.rowTimestamp(clock).minusMinutes(CHECKING_MINUTES);
    }

    private String statusOf(FileSecurityMetadata row) {
        if (!PENDING.equals(row.getScanStatus())) {
            return row.getScanStatus() == null ? UNAVAILABLE : row.getScanStatus();
        }
        boolean stale = row.getCreatedAt() == null || !row.getCreatedAt().isAfter(checkingCutoff());
        return stale ? WAITING : CHECKING;
    }

    private boolean isRescannable(FileSecurityMetadata row) {
        return rescannableKinds().contains(row.getFileKind()) && !CHECKING.equals(statusOf(row));
    }

    private QuarantinedFileDto toDto(FileSecurityMetadata row, Map<Long, String> uploaders) {
        QuarantinedFileDto dto = new QuarantinedFileDto();
        dto.setId(row.getId());
        dto.setFileKind(row.getFileKind());
        dto.setExtension(StringUtils.getFilenameExtension(row.getStoredName()));
        dto.setUploadedAt(row.getCreatedAt());
        dto.setUploaderName(uploaders.get(row.getCreatedBy()));
        dto.setStatus(statusOf(row));
        dto.setScannedAt(row.getScannedAt());
        dto.setRescannable(isRescannable(row));
        return dto;
    }

    private Map<Long, String> uploaderNames(List<FileSecurityMetadata> rows) {
        List<Long> ids = rows.stream().map(FileSecurityMetadata::getCreatedBy).filter(Objects::nonNull).distinct().toList();
        Map<Long, String> names = new HashMap<>();
        if (!ids.isEmpty()) {
            sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                            .eq(SysUser::getTenantId, AccountingTenantContextHolder.requireTenantContext())
                            .in(SysUser::getId, ids))
                    .forEach(user -> names.put(user.getId(),
                            StringUtils.hasText(user.getRealName()) ? user.getRealName() : user.getUsername()));
        }
        return names;
    }
}
