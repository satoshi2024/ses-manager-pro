package com.ses.service.certification;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.config.feature.Feature;
import com.ses.config.feature.FeatureSwitches;
import com.ses.entity.EngineerCertification;
import com.ses.mapper.EngineerCertificationMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTenantInventoryProperties;
import com.ses.service.accounting.AccountingTimezoneResolver;
import com.ses.service.scheduler.TenantAwareBatchRunner;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/** 資格期限通知の定期dispatch。候補判定はClock、母集団はlifecycle resolver、重複はDB uniqueへ委譲する。 */
@Slf4j
@Service
public class CertificationExpiryNotificationScheduler {

    private final EngineerCertificationMapper certificationMapper;
    private final CertificationExpiryService expiryService;
    private final CertificationNotificationPopulationResolver populationResolver;
    private final CertificationExpiryNotificationService notificationService;
    private final NotificationService genericNotificationService;
    private final Clock clock;
    private final AccountingTenantInventoryProperties tenantInventory;
    private final AccountingTimezoneResolver timezoneResolver;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TenantAwareBatchRunner tenantAwareBatchRunner;
    /** NF-03機能スイッチ。Spring管理外で生成した単体テスト対象ではnull（従来どおり実行）。 */
    @org.springframework.beans.factory.annotation.Autowired
    private FeatureSwitches featureSwitches;
    /** 復職後通知へ要員名を入れるための解決（#1216）。単体テスト互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.EngineerMapper engineerMapper;
    /** 復職後通知へ資格名を入れるための解決（#1216）。単体テスト互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.CertificationMapper certificationMasterMapper;

    @org.springframework.beans.factory.annotation.Autowired
    public CertificationExpiryNotificationScheduler(EngineerCertificationMapper certificationMapper,
                                                    CertificationExpiryService expiryService,
                                                    CertificationNotificationPopulationResolver populationResolver,
                                                    CertificationExpiryNotificationService notificationService,
                                                    NotificationService genericNotificationService,
                                                    Clock clock,
                                                    AccountingTenantInventoryProperties tenantInventory,
                                                    AccountingTimezoneResolver timezoneResolver) {
        this.certificationMapper = certificationMapper;
        this.expiryService = expiryService;
        this.populationResolver = populationResolver;
        this.notificationService = notificationService;
        this.genericNotificationService = genericNotificationService;
        this.clock = clock;
        this.tenantInventory = tenantInventory;
        this.timezoneResolver = timezoneResolver;
    }

    /**
     * 定期実行の入口。ShedLock の PROXY_METHOD は primitive を返す method を lock できず、呼出しごとに
     * {@code LockingNotSupportedException} になるため {@code void} にする（件数は {@link #dispatch} が返す）。
     */
    @Scheduled(cron = "0 15 3 * * ?", zone = "Asia/Tokyo")
    @SchedulerLock(name = "certificationExpiryNotificationDaily", lockAtLeastFor = "PT1M", lockAtMostFor = "PT20M")
    public void dispatchToday() {
        if (!FeatureSwitches.allows(featureSwitches, Feature.NF03)) {
            log.debug("[機能スイッチ] NF03がOFFのため資格期限通知をスキップしました");
            return;
        }
        int attempted = dispatch(null);
        log.debug("資格期限通知の定期dispatch完了: attempted={}", attempted);
    }

    public int dispatch(LocalDate asOf) {
        if (tenantAwareBatchRunner != null) {
            return tenantAwareBatchRunner.runAndSum(tenantId -> {
                ZoneId zone = timezoneResolver.resolve(tenantId);
                LocalDate tenantDate = asOf == null ? LocalDate.now(clock.withZone(zone)) : asOf;
                return dispatchTenant(tenantId, tenantDate);
            });
        }
        int attempted = 0;
        for (String tenantId : tenantInventory.requireNormalizedIds()) {
            ZoneId zone = timezoneResolver.resolve(tenantId);
            LocalDate tenantDate = asOf == null ? LocalDate.now(clock.withZone(zone)) : asOf;
            attempted += AccountingTenantContextHolder.runWithTenant(tenantId, zone,
                    () -> dispatchTenant(tenantId, tenantDate));
        }
        return attempted;
    }

    private int dispatchTenant(String tenantId, LocalDate asOf) {
        List<EngineerCertification> records = certificationMapper.selectList(new LambdaQueryWrapper<EngineerCertification>()
                .eq(EngineerCertification::getTenantId, tenantId)
                .eq(EngineerCertification::getRecordState, CertificationRecordStates.ACTIVE)
                .eq(EngineerCertification::getCurrentFlag, 1)
                .isNotNull(EngineerCertification::getExpiresOn));
        int attempted = 0;
        for (EngineerCertification record : records) {
            CertificationNotificationPopulationResolver.Population population =
                    populationResolver.resolve(tenantId, record.getEngineerId(), asOf);
            for (Long recipientId : population.recipientUserIds()) {
                if (population.reinstatement()) {
                    String key = "CERT_REINSTATEMENT:" + record.getId() + ":" + asOf + ":" + recipientId;
                    // #1216: 誰の・どの資格か分かるよう要員名・資格名・期限日を入れる。
                    // 名前を解決できない場合はIDで特定できる形に落とす（無言で省かない）。
                    String message = "[\"notification.msg.CERTIFICATION_REINSTATEMENT\", \""
                            + escapeJson(engineerLabel(tenantId, record.getEngineerId())) + "\", \""
                            + escapeJson(certificationLabel(tenantId, record.getCertificationId())) + "\", \""
                            + record.getExpiresOn() + "\"]";
                    // #1225: 要員本人は資格管理画面（menu=engineer）を開けないため本人の画面へ寄せる。
                    boolean self = recipientId.equals(population.selfUserId());
                    genericNotificationService.publishToUser(recipientId, "CERTIFICATION_REINSTATEMENT",
                            "復職後の資格期限確認", message,
                            self ? com.ses.common.constant.NotificationLinks.MY_CERTIFICATION
                                    : com.ses.common.constant.NotificationLinks.certification(record.getEngineerId(), record.getId()),
                            key, self ? "myCertificationLearningGap" : "engineer");
                    attempted++;
                } else if (notificationService.publishIfDue(record, asOf, recipientId,
                        recipientId.equals(population.selfUserId()))) {
                    attempted++;
                }
            }
        }
        return attempted;
    }

    /** 要員の表示名（#1216）。解決できない場合は要員IDで特定できる表記にする。 */
    private String engineerLabel(String tenantId, Long engineerId) {
        if (engineerMapper != null && engineerId != null) {
            com.ses.entity.Engineer engineer = engineerMapper.selectByIdForTenant(engineerId, tenantId);
            if (engineer != null) {
                String name = engineer.getInitialName() != null && !engineer.getInitialName().isBlank()
                        ? engineer.getInitialName() : engineer.getFullName();
                if (name != null && !name.isBlank()) {
                    return name;
                }
            }
        }
        return "要員ID " + engineerId;
    }

    /** 資格の表示名（#1216）。解決できない場合は資格IDで特定できる表記にする。 */
    private String certificationLabel(String tenantId, Long certificationId) {
        if (certificationMasterMapper != null && certificationId != null) {
            com.ses.entity.Certification certification =
                    certificationMasterMapper.selectByIdForTenant(certificationId, tenantId);
            if (certification != null && certification.getDisplayName() != null
                    && !certification.getDisplayName().isBlank()) {
                return certification.getDisplayName();
            }
        }
        return "資格ID " + certificationId;
    }

    /** 通知本文のJSON配列へ自由文を埋めるための最小エスケープ。 */
    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", " ").replace("\r", " ");
    }
}
