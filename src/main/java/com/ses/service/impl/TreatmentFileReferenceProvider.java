package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.ClientTreatmentInfo;
import com.ses.entity.LaborAgreement;
import com.ses.entity.TreatmentExplanationHistory;
import com.ses.mapper.ClientTreatmentInfoMapper;
import com.ses.mapper.LaborAgreementMapper;
import com.ses.mapper.TreatmentExplanationHistoryMapper;
import com.ses.service.FileReferenceProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Set;

/**
 * 待遇まわりの台帳が持つファイル保存名を孤児清掃から保護する（#1026）。
 * 協定書・派遣先情報・説明資料は文書台帳にも入るが、台帳行の保存名でも
 * 参照を主張し、文書側の参照が外れても実体を消さない。
 */
@Service
@RequiredArgsConstructor
public class TreatmentFileReferenceProvider implements FileReferenceProvider {

    private final LaborAgreementMapper laborAgreementMapper;
    private final ClientTreatmentInfoMapper clientTreatmentInfoMapper;
    private final TreatmentExplanationHistoryMapper treatmentExplanationHistoryMapper;
    private final com.ses.mapper.LaborAgreementWageCheckMapper laborAgreementWageCheckMapper;

    @Override
    public Set<String> referencedFileNames() {
        Set<String> refs = new HashSet<>();
        laborAgreementMapper.selectList(new LambdaQueryWrapper<LaborAgreement>()
                        .select(LaborAgreement::getAgreementFileName)
                        .isNotNull(LaborAgreement::getAgreementFileName))
                .forEach(a -> add(refs, a.getAgreementFileName()));
        clientTreatmentInfoMapper.selectList(new LambdaQueryWrapper<ClientTreatmentInfo>()
                        .select(ClientTreatmentInfo::getFileName)
                        .isNotNull(ClientTreatmentInfo::getFileName))
                .forEach(i -> add(refs, i.getFileName()));
        treatmentExplanationHistoryMapper.selectList(
                        new LambdaQueryWrapper<TreatmentExplanationHistory>()
                                .select(TreatmentExplanationHistory::getMaterialFileName)
                                .isNotNull(TreatmentExplanationHistory::getMaterialFileName))
                .forEach(h -> add(refs, h.getMaterialFileName()));
        // 一般賃金の確認書（#1519）。
        laborAgreementWageCheckMapper.selectList(
                        new LambdaQueryWrapper<com.ses.entity.LaborAgreementWageCheck>()
                                .select(com.ses.entity.LaborAgreementWageCheck::getFileName)
                                .isNotNull(com.ses.entity.LaborAgreementWageCheck::getFileName))
                .forEach(c -> add(refs, c.getFileName()));
        return refs;
    }

    private void add(Set<String> refs, String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return;
        }
        refs.add(fileName);
        int idx = fileName.lastIndexOf('/');
        if (idx >= 0) {
            refs.add(fileName.substring(idx + 1));
        }
    }
}
