package com.ses.privacy.production.exportpackage;

import com.ses.mapper.privacy.PrivacyExportPackageMapper;
import com.ses.mapper.privacy.PrivacyRequestMapper;
import com.ses.service.AuditLogService;
import com.ses.service.FileStorageService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;

/**
 * 撤去した DSAR の開示 package の後始末（期限の後の削除と、それまでの孤児清掃からの保護）の Spring 登録。
 * profile と機能スイッチに依存しない（期限を超えて package を残さない）。
 */
@Configuration
public class PrivacyExportPackageConfiguration {

    @Bean
    public PrivacyExportPackagePurger privacyExportPackagePurger(PrivacyExportPackageMapper packageMapper,
                                                                 PrivacyRequestMapper requestMapper,
                                                                 FileStorageService fileStorageService,
                                                                 AuditLogService auditLogService,
                                                                 PlatformTransactionManager transactionManager,
                                                                 ObjectProvider<Clock> clock) {
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        Clock resolved = clock == null ? null : clock.getIfAvailable();
        return new PrivacyExportPackagePurger(packageMapper, requestMapper, fileStorageService, auditLogService,
                transactions, resolved);
    }

    /** 開示 package の実体を孤児清掃から守る（PURGED にした package は守らない）。 */
    @Bean
    public PrivacyExportPackageFileReferenceProvider privacyExportPackageFileReferenceProvider(
            PrivacyExportPackageMapper packageMapper) {
        return new PrivacyExportPackageFileReferenceProvider(packageMapper);
    }

    @Bean
    public PrivacyExportPackagePurgeScheduler privacyExportPackagePurgeScheduler(PrivacyExportPackagePurger purger) {
        return new PrivacyExportPackagePurgeScheduler(purger);
    }
}
