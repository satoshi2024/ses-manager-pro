package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.bpmigration.BpMigrationExceptionDto;
import com.ses.entity.BpAvailability;
import com.ses.entity.BpCompany;
import com.ses.entity.BpPayment;
import com.ses.entity.BpTerms;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.service.BpMigrationService;
import com.ses.service.BpTermsResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class BpMigrationServiceImpl implements BpMigrationService {

    private final BpAvailabilityMapper availabilityMapper;
    private final BpPaymentMapper paymentMapper;
    private final BpCompanyMapper bpCompanyMapper;
    private final BpTermsResolver termsResolver;

    @Override
    public String normalizeName(String rawName) {
        // 重複候補判定（#317）と同一規則を使うため共通化した
        return com.ses.common.util.BpCompanyNameNormalizer.normalize(rawName);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void migrateLegacyBpData() {
        // 1. BpAvailability 移行
        LambdaQueryWrapper<BpAvailability> availWrapper = new LambdaQueryWrapper<>();
        availWrapper.isNull(BpAvailability::getBpCompanyId)
                .isNotNull(BpAvailability::getBpCompany);
        List<BpAvailability> unmigratedAvail = availabilityMapper.selectList(availWrapper);

        for (BpAvailability avail : unmigratedAvail) {
            String rawName = avail.getBpCompany();
            if (!StringUtils.hasText(rawName)) {
                continue;
            }
            BpCompany company = findOrCreateProvisionalCompany(rawName);
            avail.setBpCompanyId(company.getId());
            // #1690でversion列が付いたため、同時編集と重なった0件を成功扱いしない。
            if (availabilityMapper.updateById(avail) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        }

        // 2. BpPayment 移行
        LambdaQueryWrapper<BpPayment> payWrapper = new LambdaQueryWrapper<>();
        payWrapper.isNull(BpPayment::getBpCompanyId)
                .isNotNull(BpPayment::getPayeeCompanyName);
        List<BpPayment> unmigratedPayments = paymentMapper.selectList(payWrapper);

        for (BpPayment pay : unmigratedPayments) {
            String rawName = pay.getPayeeCompanyName();
            if (!StringUtils.hasText(rawName)) {
                continue;
            }
            BpCompany company = findOrCreateProvisionalCompany(rawName);
            pay.setBpCompanyId(company.getId());

            // スナップショットが未設定なら過去表示保護のために設定
            if (!StringUtils.hasText(pay.getBpCompanyNameSnapshot())) {
                pay.setBpCompanyNameSnapshot(rawName);
            }

            if (!StringUtils.hasText(pay.getTermsSnapshotJson())) {
                LocalDate targetDate = pay.getPaidDate() != null ? pay.getPaidDate() : LocalDate.now();
                BpTerms activeTerms = termsResolver.resolveTermsAsOf(company.getId(), targetDate);
                if (activeTerms != null) {
                    pay.setTermsSnapshotJson(buildTermsJson(activeTerms));
                }
            }
            paymentMapper.updateById(pay);
        }
    }

    @Override
    public List<BpMigrationExceptionDto> getMigrationExceptions() {
        List<BpMigrationExceptionDto> exceptions = new ArrayList<>();

        // 空名または未解決データ
        LambdaQueryWrapper<BpAvailability> availWrapper = new LambdaQueryWrapper<>();
        availWrapper.isNull(BpAvailability::getBpCompanyId);
        availabilityMapper.selectList(availWrapper).forEach(a -> {
            exceptions.add(BpMigrationExceptionDto.builder()
                    .sourceType("AVAILABILITY")
                    .sourceId(a.getId())
                    .rawCompanyName(a.getBpCompany())
                    .normalizedCompanyName(normalizeName(a.getBpCompany()))
                    .reason("UNASSIGNED_BP_ID")
                    .build());
        });

        LambdaQueryWrapper<BpPayment> payWrapper = new LambdaQueryWrapper<>();
        payWrapper.isNull(BpPayment::getBpCompanyId);
        paymentMapper.selectList(payWrapper).forEach(p -> {
            exceptions.add(BpMigrationExceptionDto.builder()
                    .sourceType("PAYMENT")
                    .sourceId(p.getId())
                    .rawCompanyName(p.getPayeeCompanyName())
                    .normalizedCompanyName(normalizeName(p.getPayeeCompanyName()))
                    .reason("UNASSIGNED_BP_ID")
                    .build());
        });

        // 同名別法人の候補衝突: 正規化後の名称が同一でraw名が異なる組合せを警告（自動統合しない）
        Map<String, Set<String>> byNormalized = new java.util.LinkedHashMap<>();
        for (BpAvailability a : availabilityMapper.selectList(new LambdaQueryWrapper<BpAvailability>()
                .isNull(BpAvailability::getBpCompanyId)
                .isNotNull(BpAvailability::getBpCompany))) {
            String norm = normalizeName(a.getBpCompany());
            if (!norm.isEmpty()) {
                byNormalized.computeIfAbsent(norm, k -> new java.util.LinkedHashSet<>()).add(a.getBpCompany());
            }
        }
        for (BpPayment p : paymentMapper.selectList(new LambdaQueryWrapper<BpPayment>()
                .isNull(BpPayment::getBpCompanyId)
                .isNotNull(BpPayment::getPayeeCompanyName))) {
            String norm = normalizeName(p.getPayeeCompanyName());
            if (!norm.isEmpty()) {
                byNormalized.computeIfAbsent(norm, k -> new java.util.LinkedHashSet<>()).add(p.getPayeeCompanyName());
            }
        }
        byNormalized.entrySet().stream()
                .filter(e -> e.getValue().size() > 1)
                .forEach(e -> exceptions.add(BpMigrationExceptionDto.builder()
                        .sourceType("CANDIDATE")
                        .normalizedCompanyName(e.getKey())
                        .rawCompanyName(String.join(" / ", e.getValue()))
                        .reason("DUPLICATE_NORMALIZED_NAME")
                        .build()));

        return exceptions;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void resolveMigrationException(String sourceType, Long sourceId, Long bpCompanyId) {
        BpCompany company = bpCompanyMapper.selectById(bpCompanyId);
        if (company == null) {
            throw new BusinessException(404, "指定されたBP会社が存在しません");
        }

        if ("AVAILABILITY".equalsIgnoreCase(sourceType)) {
            BpAvailability avail = availabilityMapper.selectById(sourceId);
            if (avail != null) {
                avail.setBpCompanyId(bpCompanyId);
                if (availabilityMapper.updateById(avail) != 1) {
                    throw BusinessException.of(409, "error.common.optimisticLock");
                }
            }
        } else if ("PAYMENT".equalsIgnoreCase(sourceType)) {
            BpPayment pay = paymentMapper.selectById(sourceId);
            if (pay != null) {
                pay.setBpCompanyId(bpCompanyId);
                if (!StringUtils.hasText(pay.getBpCompanyNameSnapshot())) {
                    pay.setBpCompanyNameSnapshot(pay.getPayeeCompanyName());
                }
                if (!StringUtils.hasText(pay.getTermsSnapshotJson())) {
                    LocalDate targetDate = pay.getPaidDate() != null ? pay.getPaidDate() : LocalDate.now();
                    BpTerms activeTerms = termsResolver.resolveTermsAsOf(bpCompanyId, targetDate);
                    if (activeTerms != null) {
                        pay.setTermsSnapshotJson(buildTermsJson(activeTerms));
                    }
                }
                paymentMapper.updateById(pay);
            }
        }
    }

    /** 帳簿に関わる変更前後の記録（#1579）。会計帳簿のスイッチが OFF なら何もしない。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlBusinessMasterHistoryRecorder masterHistoryRecorder;

    private BpCompany findOrCreateProvisionalCompany(String rawName) {
        String norm = normalizeName(rawName);
        LambdaQueryWrapper<BpCompany> normalizedWrapper = new LambdaQueryWrapper<>();
        normalizedWrapper.eq(BpCompany::getNormalizedName, norm);
        BpCompany normalizedMatch = bpCompanyMapper.selectOne(normalizedWrapper);
        if (normalizedMatch != null) {
            return normalizedMatch;
        }

        LambdaQueryWrapper<BpCompany> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(BpCompany::getLegalName, rawName);
        BpCompany exactMatch = bpCompanyMapper.selectOne(wrapper);
        if (exactMatch != null) {
            return exactMatch;
        }

        // 仮BP生成
        BpCompany provisional = BpCompany.builder()
                .tenantId(1L)
                .legalName(rawName)
                .normalizedName(norm)
                .entityType("PROVISIONAL")
                .status("ACTIVE")
                .build();
        bpCompanyMapper.insert(provisional);
        if (masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
            masterHistoryRecorder.bpCompany(null, provisional);
        }
        return provisional;
    }

    private String buildTermsJson(BpTerms terms) {
        return String.format("{\"closingDay\":%d,\"paymentMonthOffset\":%d,\"paymentDay\":%d,\"feeBearer\":\"%s\",\"maxPaymentDays\":%d}",
                terms.getClosingDay(), terms.getPaymentMonthOffset(), terms.getPaymentDay(), terms.getFeeBearer(), terms.getMaxPaymentDays());
    }
}
