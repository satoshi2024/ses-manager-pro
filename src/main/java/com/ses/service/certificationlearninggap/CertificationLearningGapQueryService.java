package com.ses.service.certificationlearninggap;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.certificationlearninggap.CertificationLearningGapFilter;
import com.ses.dto.certificationlearninggap.CertificationLearningGapRow;
import org.springframework.security.core.Authentication;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/** A1のlist/detail/count/exportが共有するeffective engineer population query。 */
public interface CertificationLearningGapQueryService {

    Page<CertificationLearningGapRow> page(CertificationLearningGapFilter filter, long current, long size,
                                           Authentication authentication);

    long count(CertificationLearningGapFilter filter, Authentication authentication);

    CertificationLearningGapRow detail(Long engineerId, CertificationLearningGapFilter filter,
                                       Authentication authentication);

    List<CertificationLearningGapRow> export(CertificationLearningGapFilter filter,
                                             Authentication authentication);

    /** managerのorg∩DataScopeを含む、指定日現在の表示可能engineer ID。 */
    Set<Long> visibleEngineerIds(LocalDate asOf);

    /**
     * 資格番号の全桁を明示操作で表示する（#1150）。一覧・詳細の応答には全桁を含めず、
     * この操作のときだけ復号し、だれが・いつ・どの要員の番号を見たかを監査ログへ残す。
     * 監査を残せない場合は全桁を返さない（fail-closed）。
     */
    String revealCertificateNumber(Long engineerId, Long recordId, Authentication authentication);
}
