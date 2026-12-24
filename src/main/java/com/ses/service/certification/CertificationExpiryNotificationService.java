package com.ses.service.certification;

import com.ses.dto.certification.CertificationExpiryCandidate;
import com.ses.entity.EngineerCertification;
import com.ses.service.NotificationService;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.time.Clock;

/** 期限通知の発行境界。重複排除はNotificationServiceとDB uniqueへ委譲する。 */
@Service
public class CertificationExpiryNotificationService {

    private final CertificationExpiryService certificationExpiryService;
    private final NotificationService notificationService;
    private final Clock clock;
    /** だれの・どの資格かを知らせに入れるための解決（#1265）。単体テスト互換のため任意注入。 */
    @Autowired(required = false)
    private com.ses.mapper.EngineerMapper engineerMapper;
    @Autowired(required = false)
    private com.ses.mapper.CertificationMapper certificationMasterMapper;

    public CertificationExpiryNotificationService(CertificationExpiryService certificationExpiryService,
                                                  NotificationService notificationService) {
        this(certificationExpiryService, notificationService,
                Clock.system(java.time.ZoneId.of("Asia/Tokyo")));
    }

    @Autowired
    public CertificationExpiryNotificationService(CertificationExpiryService certificationExpiryService,
                                                  NotificationService notificationService, Clock clock) {
        this.certificationExpiryService = certificationExpiryService;
        this.notificationService = notificationService;
        this.clock = clock;
    }

    public boolean publishIfDue(EngineerCertification record, Long recipientUserId) {
        return publishIfDue(record, LocalDate.now(clock), recipientUserId);
    }

    public boolean publishIfDue(EngineerCertification record, LocalDate asOf, Long recipientUserId) {
        return publishIfDue(record, asOf, recipientUserId, false);
    }

    /** #1225: 要員本人宛（self）は資格管理画面ではなく本人の資格画面へ寄せる。 */
    public boolean publishIfDue(EngineerCertification record, LocalDate asOf, Long recipientUserId,
                                boolean self) {
        CertificationExpiryCandidate candidate = certificationExpiryService.evaluate(record, asOf, recipientUserId);
        if (candidate == null) {
            return false;
        }
        notificationService.publishToUser(recipientUserId, "CERTIFICATION_EXPIRY",
                com.ses.service.notification.NotificationMessageText.keyForm(
                        "notification.title.CERTIFICATION_EXPIRY"),
                com.ses.service.notification.NotificationMessageText.keyForm(
                        "notification.msg.CERTIFICATION_EXPIRY", engineerLabel(record), certificationLabel(record),
                        String.valueOf(candidate.thresholdDays())),
                self ? com.ses.common.constant.NotificationLinks.MY_CERTIFICATION
                        : com.ses.common.constant.NotificationLinks.certification(candidate.engineerId(), candidate.recordId()),
                candidate.semanticKey(), self ? "myCertificationLearningGap" : "engineer");
        return true;
    }

    /** 要員の表示名（イニシャル優先）。解決できなければ番号で特定できる表記にする。 */
    private String engineerLabel(EngineerCertification record) {
        com.ses.entity.Engineer engineer = engineerMapper == null || record.getEngineerId() == null ? null
                : engineerMapper.selectByIdForTenant(record.getEngineerId(), record.getTenantId());
        if (engineer != null) {
            if (engineer.getInitialName() != null && !engineer.getInitialName().isBlank()) {
                return engineer.getInitialName();
            }
            if (engineer.getFullName() != null && !engineer.getFullName().isBlank()) {
                return engineer.getFullName();
            }
        }
        return "#" + record.getEngineerId();
    }

    /** 資格の名前。解決できなければ番号で特定できる表記にする。 */
    private String certificationLabel(EngineerCertification record) {
        com.ses.entity.Certification certification =
                certificationMasterMapper == null || record.getCertificationId() == null ? null
                        : certificationMasterMapper.selectById(record.getCertificationId());
        if (certification != null && certification.getDisplayName() != null
                && !certification.getDisplayName().isBlank()
                && java.util.Objects.equals(certification.getTenantId(), record.getTenantId())) {
            return certification.getDisplayName();
        }
        return "#" + record.getCertificationId();
    }
}
