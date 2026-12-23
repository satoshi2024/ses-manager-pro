package com.ses.service.compliance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.ClientTreatmentInfo;
import com.ses.mapper.ClientTreatmentInfoMapper;
import com.ses.service.DocumentService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

/**
 * 派遣先待遇情報の受領ファイルの保存期限を、契約の終了日の変更に合わせて延ばす（#1026）。
 * 保存は派遣の終わりから3年。終了日を早めたときは短くしない。
 */
@Service
@RequiredArgsConstructor
public class ClientTreatmentInfoRetentionService {

    private final ClientTreatmentInfoMapper clientTreatmentInfoMapper;
    /** 契約と文書台帳の相互参照を起動時に固定しないため、使うときに取り出す。 */
    private final ObjectProvider<DocumentService> documentServiceProvider;

    /** 保存期間の起算日。契約の終了日（受領日の方が遅ければ受領日）。 */
    public static LocalDate retentionStart(LocalDate contractEnd, LocalDate receivedDate) {
        return contractEnd == null || (receivedDate != null && receivedDate.isAfter(contractEnd))
                ? receivedDate : contractEnd;
    }

    /** 終了日が無くなったときは期限を決められないため、何もしない（次に終了日が決まったときに延ばす）。 */
    @Transactional(rollbackFor = Exception.class)
    public void extendForContractEnd(String tenantId, Long contractId, LocalDate contractEnd) {
        if (contractId == null || contractEnd == null) {
            return;
        }
        List<ClientTreatmentInfo> infos = clientTreatmentInfoMapper.selectList(
                new LambdaQueryWrapper<ClientTreatmentInfo>()
                        .eq(ClientTreatmentInfo::getTenantId, tenantId)
                        .eq(ClientTreatmentInfo::getContractId, contractId)
                        .isNotNull(ClientTreatmentInfo::getDocumentId)
                        .orderByAsc(ClientTreatmentInfo::getDocumentId));
        for (ClientTreatmentInfo info : infos) {
            documentServiceProvider.getObject().extendRetention(
                    info.getDocumentId(), retentionStart(contractEnd, info.getReceivedDate()));
        }
    }
}
