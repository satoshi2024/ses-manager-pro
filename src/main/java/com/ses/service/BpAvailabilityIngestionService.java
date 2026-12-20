package com.ses.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.bpavailability.ReviewedBpAvailabilityDto;
import com.ses.entity.BpAvailabilityIngestion;
import org.springframework.web.multipart.MultipartFile;

public interface BpAvailabilityIngestionService extends IService<BpAvailabilityIngestion> {

    Page<BpAvailabilityIngestion> pageForCurrentTenant(Page<BpAvailabilityIngestion> page, String status);

    BpAvailabilityIngestion getForCurrentTenant(Long id);

    BpAvailabilityIngestion createJob(MultipartFile file);

    BpAvailabilityIngestion createJobFromPaste(String text);

    void parseAsync(Long id);

    /** 非同期実行へtenantを明示的に引き渡す。親threadのThreadLocalには依存しない。 */
    void parseAsync(Long id, String tenantId);

    /** 非同期実行へtenantと法人IDを明示的に引き渡す。SecurityContextに依存しない。 */
    void parseAsync(Long id, String tenantId, Long expectedLegalEntityId);

    /**
     * 操作利用者（作成者・再解析者）を非同期解析へ引き継ぐ（#819）。
     * AI外部送信の利用者上限と監査主体に使う。nullならjob作成者へ倒す。
     */
    default void parseAsync(Long id, String tenantId, Long expectedLegalEntityId, Long operatorUserId) {
        parseAsync(id, tenantId, expectedLegalEntityId);
    }

    void reparse(Long id);

    void saveReview(Long id, ReviewedBpAvailabilityDto dto);

    Long confirm(Long id, ReviewedBpAvailabilityDto dto);

    void reject(Long id, String reason);
}
