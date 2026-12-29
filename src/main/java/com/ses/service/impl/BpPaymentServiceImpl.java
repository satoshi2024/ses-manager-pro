package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.bp.BpPaymentTreeDto;
import com.ses.entity.BpPayment;
import com.ses.entity.BpCompany;
import com.ses.entity.WorkRecord;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.BpPaymentService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.WorkRecordService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class BpPaymentServiceImpl implements BpPaymentService {

    private final BpPaymentMapper bpPaymentMapper;
    private final WorkRecordMapper workRecordMapper;
    private final MonthlyClosingService monthlyClosingService;
    private final BpCompanyMapper bpCompanyMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private WorkRecordService workRecordService;

    private void assertWorkRecordAllowed(Long workRecordId) {
        if (workRecordService != null) {
            workRecordService.assertAllowed(workRecordId);
        }
    }

    private String tenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }

    @Override
    public void assertAllowed(Long bpPaymentId) {
        BpPayment payment = bpPaymentMapper.selectById(bpPaymentId);
        if (payment == null) {
            throw BusinessException.of("error.bpPayment.notFound");
        }
        assertWorkRecordAllowed(payment.getWorkRecordId());
    }

    @Override
    public List<BpPaymentTreeDto> getTreeByWorkRecordId(Long workRecordId) {
        assertWorkRecordAllowed(workRecordId);
        List<BpPayment> payments = bpPaymentMapper.selectByWorkRecordIdOrderByLayer(workRecordId);
        if (payments == null || payments.isEmpty()) {
            return new ArrayList<>();
        }

        List<BpPaymentTreeDto> dtos = payments.stream().map(p -> {
            BpPaymentTreeDto dto = new BpPaymentTreeDto();
            BeanUtils.copyProperties(p, dto);
            dto.setChildren(new ArrayList<>());
            return dto;
        }).collect(Collectors.toList());

        Map<Long, BpPaymentTreeDto> dtoMap = dtos.stream().collect(Collectors.toMap(BpPaymentTreeDto::getId, d -> d));
        List<BpPaymentTreeDto> rootNodes = new ArrayList<>();

        for (BpPaymentTreeDto dto : dtos) {
            if (dto.getParentPaymentId() == null) {
                rootNodes.add(dto);
            } else {
                BpPaymentTreeDto parent = dtoMap.get(dto.getParentPaymentId());
                if (parent != null) {
                    parent.getChildren().add(dto);
                } else {
                    rootNodes.add(dto);
                }
            }
        }

        for (BpPaymentTreeDto root : rootNodes) {
            calculateMarginRecursive(root);
        }

        return rootNodes;
    }

    private void calculateMarginRecursive(BpPaymentTreeDto node) {
        BigDecimal childrenTotal = BigDecimal.ZERO;
        if (node.getChildren() != null && !node.getChildren().isEmpty()) {
            for (BpPaymentTreeDto child : node.getChildren()) {
                calculateMarginRecursive(child);
                if (child.getAmount() != null) {
                    childrenTotal = childrenTotal.add(child.getAmount());
                }
            }
        }
        if (node.getAmount() != null) {
            node.setMargin(node.getAmount().subtract(childrenTotal));
        } else {
            node.setMargin(BigDecimal.ZERO);
        }
    }

    /** 金額上限は t_bp_payment.amount DECIMAL(12,0) に合わせる（#405）。 */
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999");
    /** 備考上限は t_bp_payment.remarks VARCHAR(500) に合わせる（#405）。 */
    private static final int MAX_REMARKS_LENGTH = 500;

    private static void validateAmount(BigDecimal amount, boolean required) {
        if (amount == null) {
            if (required) {
                throw BusinessException.of(400, "error.bpPayment.amountRequired");
            }
            return;
        }
        // 0以下・上限超過・小数（円未満）はDB制約例外の500にせず400で返す
        if (amount.signum() <= 0 || amount.compareTo(MAX_AMOUNT) > 0
                || amount.stripTrailingZeros().scale() > 0) {
            throw BusinessException.of(400, "error.bpPayment.amountInvalid");
        }
    }

    private static void validateRemarks(String remarks) {
        if (remarks != null && remarks.length() > MAX_REMARKS_LENGTH) {
            throw BusinessException.of(400, "error.bpPayment.remarksTooLong");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpPayment addLayer(BpPayment bpPayment) {
        validateAmount(bpPayment.getAmount(), true);
        validateRemarks(bpPayment.getRemarks());
        // 会社名の自由入力廃止（R2.4 / S06-P1-01）: 全write経路でBP会社ID必須。名称はマスタsnapshotのみ。
        if (bpPayment.getBpCompanyId() == null) {
            throw BusinessException.of(400, "error.bpPayment.bpCompanyRequired");
        }
        if (bpPayment.getLayerOrder() == null) {
            // 未指定は従来どおりDB既定の1階層目として扱う
            bpPayment.setLayerOrder(1);
        } else if (bpPayment.getLayerOrder() < 1) {
            throw BusinessException.of(400, "error.bpPayment.layerOrderInvalid");
        }
        if (bpPayment.getStatus() != null && !"未払".equals(bpPayment.getStatus())) {
            // 新規階層を支払済で作る等の状態偽装は専用APIを迂回するため拒否する
            throw BusinessException.of(400, "error.bpPayment.statusInvalid");
        }
        BpCompany company = bpCompanyMapper.selectById(bpPayment.getBpCompanyId());
        if (company == null) {
            throw BusinessException.of(400, "error.bpPayment.bpCompanyInvalid");
        }
        bpPayment.setBpCompanyNameSnapshot(company.getLegalName());
        if (!org.springframework.util.StringUtils.hasText(bpPayment.getPayeeCompanyName())) {
            bpPayment.setPayeeCompanyName(company.getLegalName());
        }
        if (bpPayment.getWorkRecordId() != null) {
            assertWorkRecordAllowed(bpPayment.getWorkRecordId());
            WorkRecord wr = workRecordMapper.selectByIdForTenant(bpPayment.getWorkRecordId(), tenant());
            if (wr != null) {
                monthlyClosingService.assertOpenForUpdate(wr.getWorkMonth());
            }
        }

        Long count = bpPaymentMapper.selectCount(new LambdaQueryWrapper<BpPayment>()
                .eq(BpPayment::getWorkRecordId, bpPayment.getWorkRecordId())
                .eq(BpPayment::getLayerOrder, bpPayment.getLayerOrder()));
        if (count > 0) {
            throw BusinessException.of("error.bpPayment.duplicateLayer");
        }

        if (bpPayment.getParentPaymentId() != null) {
            BpPayment parent = bpPaymentMapper.selectById(bpPayment.getParentPaymentId());
            if (parent == null || !parent.getWorkRecordId().equals(bpPayment.getWorkRecordId())) {
                throw BusinessException.of("error.bpPayment.parentInvalid");
            }
            if (parent.getLayerOrder() >= bpPayment.getLayerOrder()) {
                throw BusinessException.of("error.bpPayment.parentOrderInvalid");
            }
        }

        if (bpPayment.getStatus() == null) {
            bpPayment.setStatus("未払");
        }
        if (bpPayment.getCompanyBearsPaymentFlag() == null) {
            bpPayment.setCompanyBearsPaymentFlag(bpPayment.getLayerOrder() == 1 ? 1 : 0);
        }
        if (bpPayment.getTaxConfirmedFlag() == null) {
            bpPayment.setTaxConfirmedFlag(0);
        }
        try {
            bpPaymentMapper.insert(bpPayment);
        } catch (DuplicateKeyException ex) {
            throw BusinessException.of("error.bpPayment.duplicateLayer");
        }
        return bpPayment;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpPayment updateLayer(Long id, BpPayment bpPayment) {
        BpPayment existing = bpPaymentMapper.selectById(id);
        if (existing == null) {
            throw BusinessException.of("error.bpPayment.notFound");
        }
        assertWorkRecordAllowed(existing.getWorkRecordId());
        if (existing.getWorkRecordId() != null) {
            WorkRecord wr = workRecordMapper.selectByIdForTenant(existing.getWorkRecordId(), tenant());
            if (wr != null) {
                monthlyClosingService.assertOpenForUpdate(wr.getWorkMonth());
            }
        }
        if ((bpPayment.getStatus() != null && !Objects.equals(existing.getStatus(), bpPayment.getStatus()))
                || (bpPayment.getPaidDate() != null && !Objects.equals(existing.getPaidDate(), bpPayment.getPaidDate()))) {
            throw BusinessException.of("error.bpPayment.statusDedicatedApi");
        }
        validateAmount(bpPayment.getAmount(), false);
        validateRemarks(bpPayment.getRemarks());
        if ("支払済".equals(existing.getStatus())
                && bpPayment.getAmount() != null
                && existing.getAmount() != null
                && existing.getAmount().compareTo(bpPayment.getAmount()) != 0) {
            throw BusinessException.of("error.bpPayment.paidAmountEdit");
        }

        // 税抜額を変えたら保存済みの税額・税込額は古くなる。税確認済みのままにすると
        // 会計帳簿が古い税込額で計上するため、未確認に戻して再確認を促す（#1565）。
        boolean amountChanged = bpPayment.getAmount() != null && existing.getAmount() != null
                && existing.getAmount().compareTo(bpPayment.getAmount()) != 0;
        if (bpPayment.getAmount() != null) {
            existing.setAmount(bpPayment.getAmount());
        }
        if (amountChanged) {
            existing.setTaxConfirmedFlag(0);
        }
        existing.setRemarks(bpPayment.getRemarks());
        UpdateWrapper<BpPayment> update = new UpdateWrapper<BpPayment>()
                .eq("id", id)
                .eq("status", existing.getStatus())
                .set(bpPayment.getAmount() != null, "amount", bpPayment.getAmount())
                .set(amountChanged, "tax_confirmed_flag", 0)
                .set(bpPayment.getRemarks() != null, "remarks", bpPayment.getRemarks())
                .setSql("version = version + 1");
        int updated = bpPaymentMapper.update(null, update);
        if (updated == 0) {
            throw BusinessException.of("error.common.optimisticLock");
        }
        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteLayer(Long id) {
        BpPayment existing = bpPaymentMapper.selectById(id);
        if (existing == null) {
            throw BusinessException.of("error.bpPayment.notFound");
        }
        assertWorkRecordAllowed(existing.getWorkRecordId());
        if (existing.getWorkRecordId() != null) {
            WorkRecord wr = workRecordMapper.selectByIdForTenant(existing.getWorkRecordId(), tenant());
            if (wr != null) {
                monthlyClosingService.assertOpenForUpdate(wr.getWorkMonth());
            }
        }
        if ("支払済".equals(existing.getStatus())) {
            throw BusinessException.of("error.bpPayment.paidDelete");
        }
        Long childCount = bpPaymentMapper.selectCount(new LambdaQueryWrapper<BpPayment>()
                .eq(BpPayment::getParentPaymentId, id));
        if (childCount > 0) {
            throw BusinessException.of("error.bpPayment.hasChildren");
        }
        bpPaymentMapper.deleteById(id);
    }
}
