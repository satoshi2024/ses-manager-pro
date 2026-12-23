package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ClientTreatmentInfo;
import com.ses.entity.Contract;
import com.ses.mapper.ClientTreatmentInfoMapper;
import com.ses.service.ContractService;
import com.ses.service.compliance.ClientTreatmentInfoRetentionService;
import com.ses.service.compliance.ComplianceTenantResolver;
import com.ses.service.compliance.TreatmentAccess;
import com.ses.service.compliance.TreatmentDocumentRegistrar;
import com.ses.service.compliance.TreatmentScheme;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.List;

/**
 * 派遣先からの待遇情報（#1026、派遣法26条7項）。
 * 管理者とHRだけ。変更は上書きせず新しい行を足す。
 * 受領ファイルは文書台帳（CLIENT_TREATMENT_INFO）へ入れる。
 * 保存期間は派遣の終わりから3年を初期値とし、起算日には
 * 契約の終了日を入れる。契約の終了日が変わったら
 * {@link ClientTreatmentInfoRetentionService} が期限を延ばす。
 * 終了日の無い契約は期限を未設定にし、廃棄候補にしない。
 */
@Service
@RequiredArgsConstructor
public class ClientTreatmentInfoServiceImpl {

    private final ClientTreatmentInfoMapper clientTreatmentInfoMapper;
    private final ContractService contractService;
    private final DataScopeService dataScopeService;
    private final TreatmentDocumentRegistrar documentRegistrar;
    private final ComplianceTenantResolver tenantResolver;

    public List<ClientTreatmentInfo> list(Long contractId) {
        TreatmentAccess.assertAdminOrHr();
        requireContract(contractId);
        return clientTreatmentInfoMapper.selectList(new LambdaQueryWrapper<ClientTreatmentInfo>()
                .eq(ClientTreatmentInfo::getTenantId, tenantId())
                .eq(ClientTreatmentInfo::getContractId, contractId)
                .orderByDesc(ClientTreatmentInfo::getReceivedDate)
                .orderByDesc(ClientTreatmentInfo::getId));
    }

    @Transactional(rollbackFor = Exception.class)
    public ClientTreatmentInfo create(Long contractId, String treatmentScheme,
                                      LocalDate receivedDate, String summary,
                                      MultipartFile file) {
        TreatmentAccess.assertAdminOrHr();
        Contract contract = requireContract(contractId);
        if (!TreatmentScheme.isKnown(treatmentScheme)) {
            throw BusinessException.of(400, "clientTreatmentInfo.error.invalidScheme");
        }
        if (receivedDate == null) {
            throw BusinessException.of(400, "clientTreatmentInfo.error.receivedDateRequired");
        }
        ClientTreatmentInfo info = new ClientTreatmentInfo();
        info.setTenantId(tenantId());
        info.setContractId(contractId);
        info.setTreatmentScheme(treatmentScheme);
        info.setReceivedDate(receivedDate);
        info.setSummary(StringUtils.hasText(summary) ? summary.trim() : null);
        if (file != null && !file.isEmpty()) {
            LocalDate retentionStart = ClientTreatmentInfoRetentionService.retentionStart(
                    contract.getEndDate(), receivedDate);
            TreatmentDocumentRegistrar.Registered registered = documentRegistrar.register(
                    "CLIENT_TREATMENT_INFO", "INCOMING", "派遣先待遇情報",
                    retentionStart, "CONTRACT", contractId, file,
                    contract.getEndDate() == null);
            info.setDocumentId(registered.documentId());
            info.setFileName(registered.fileName());
        }
        clientTreatmentInfoMapper.insert(info);
        return clientTreatmentInfoMapper.selectById(info.getId());
    }

    private Contract requireContract(Long contractId) {
        Contract contract = contractId == null ? null : contractService.getById(contractId);
        if (contract == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        dataScopeService.assertAllowedContract(contractId);
        return contract;
    }

    private String tenantId() {
        return tenantResolver.currentTenantId();
    }
}
