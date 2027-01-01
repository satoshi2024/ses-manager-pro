package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Project;
import com.ses.entity.Proposal;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.service.ProjectService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.Serializable;
import java.util.List;

/**
 * 案件サービス実装クラス
 */
@Service
@RequiredArgsConstructor
public class ProjectServiceImpl extends ServiceImpl<ProjectMapper, Project> implements ProjectService {

    private final ContractMapper contractMapper;
    private final ProposalMapper proposalMapper;
    private final CustomerMapper customerMapper;
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.ProjectSkillService> projectSkillServiceProvider;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    /** generic service.saveも顧客の権威法人を通すため、取込/変換の迂回保存を許さない。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean save(Project entity) {
        bindLegalEntity(entity, entity == null ? null : entity.getCustomerId(), null);
        return super.save(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateById(Project entity) {
        if (entity == null || entity.getId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Project old = baseMapper.selectByIdForTenant(entity.getId(), tenantId);
        if (old == null) throw BusinessException.of(404, "error.scope.notFound");
        // version未設定の汎用更新は楽観ロックを素通りし後勝ち上書きになる（#854）。
        // 内部呼出（一括ステータス更新等）は読取済み行のversionを必ず持つ。
        // tenant外の404を先に返すため、存在確認の後に判定する。
        if (entity.getVersion() == null) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        Long customerId = entity.getCustomerId() == null ? old.getCustomerId() : entity.getCustomerId();
        bindLegalEntity(entity, customerId, old);
        return super.updateById(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeById(Serializable id) {
        Long projectId = Long.valueOf(id.toString());
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Project current = baseMapper.selectByIdForTenant(projectId, tenantId);
        if (current == null) return false;
        bindLegalEntity(current, current.getCustomerId(), current);
        long contracts = contractMapper.selectCountForTenant(
                new LambdaQueryWrapper<Contract>().eq(Contract::getProjectId, projectId),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        if (contracts > 0) {
            throw BusinessException.of("error.project.delete.hasContract");
        }
        long openProposals = proposalMapper.selectCount(new LambdaQueryWrapper<Proposal>()
                .eq(Proposal::getProjectId, projectId)
                .notIn(Proposal::getStatus, List.of("成約", "見送り")));
        if (openProposals > 0) {
            throw BusinessException.of("error.project.delete.hasProposal");
        }
        return super.removeById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveProjectWithSkills(com.ses.dto.project.ProjectSaveDto dto) {
        Project project = new Project();
        org.springframework.beans.BeanUtils.copyProperties(dto, project);
        // 新規作成ではクライアント送信のversionを採番値として受け付けない（#854）。
        project.setVersion(null);
        bindLegalEntity(project, dto.getCustomerId(), null);
        this.save(project);
        dto.setId(project.getId());
        dto.setVersion(project.getVersion());
        if (dto.getSkills() != null) {
            replaceProjectSkills(dto.getId(), dto.getSkills(), "案件作成");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateProjectWithSkills(com.ses.dto.project.ProjectSaveDto dto) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Project old = baseMapper.selectByIdForTenant(dto.getId(), tenantId);
        if (old == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // #854: 同時編集の後勝ち消失を防ぐ。未送信（・負数）は400、版不一致は409。
        // tenant外は上の404が先に返るため、存在有無を版エラーで漏らさない。
        if (dto.getVersion() == null || dto.getVersion() < 0) {
            throw BusinessException.of(400, "error.project.validation.versionRequired");
        }
        if (!dto.getVersion().equals(old.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (old.getCustomerId() != null && !old.getCustomerId().equals(dto.getCustomerId())) {
            long contracts = contractMapper.selectCountForTenant(
                    new LambdaQueryWrapper<Contract>().eq(Contract::getProjectId, dto.getId()),
                    com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
            if (contracts > 0) {
                throw BusinessException.of(409, "error.project.update.hasContract");
            }
            long openProposals = proposalMapper.selectCount(new LambdaQueryWrapper<Proposal>()
                    .eq(Proposal::getProjectId, dto.getId())
                    .notIn(Proposal::getStatus, List.of("成約", "見送り")));
            if (openProposals > 0) {
                throw BusinessException.of(409, "error.project.update.hasProposal");
            }
        }
        Project project = new Project();
        org.springframework.beans.BeanUtils.copyProperties(dto, project);
        bindLegalEntity(project, dto.getCustomerId(), old);
        // OptimisticLockerInnerInterceptor が version を条件にCASし、成功時に+1する。
        // 読取後に並行更新が入れば0件となり、後勝ちで上書きせず409で全体を戻す（#854）。
        boolean updated = this.updateById(project);
        if (!updated) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        clearEmptiedOptionalFields(dto, old);
        if (dto.getSkills() != null) {
            replaceProjectSkills(dto.getId(), dto.getSkills(), "案件更新");
        }
        return updated;
    }

    /**
     * 編集で空にした任意項目（単価下限・上限、募集人数、期間・勤務地・優先度・概要・備考）を
     * NULL に戻す（#524・#1560）。
     * updateById は update-strategy: not_null で null を飛ばすため、明示送信された null だけを
     * 列指定の UpdateWrapper で書く。FieldStrategy.ALWAYS は疎な更新で他経路の値まで消すため使わない。
     */
    private void clearEmptiedOptionalFields(com.ses.dto.project.ProjectSaveDto dto, Project old) {
        java.util.Set<String> present = dto.getPresentClearableFields();
        // 本体更新は #854 でCAS済み（versionは読取時+1）。NULLクリアは本体更新後の
        // 法人・versionを条件にし、その後の並行更新を上書きしない（0件は409で全体を戻す）。
        // t_project に tenant 列は無く、tenant 境界は顧客経由のため法人IDで代える。
        LambdaUpdateWrapper<Project> wrapper = new LambdaUpdateWrapper<Project>()
                .eq(Project::getId, dto.getId())
                .eq(Project::getLegalEntityId, old.getLegalEntityId())
                .eq(Project::getVersion, dto.getVersion() + 1);
        boolean clear = false;
        if (present.contains("unitPriceMin") && dto.getUnitPriceMin() == null) {
            wrapper.set(Project::getUnitPriceMin, null);
            clear = true;
        }
        if (present.contains("unitPriceMax") && dto.getUnitPriceMax() == null) {
            wrapper.set(Project::getUnitPriceMax, null);
            clear = true;
        }
        if (present.contains("requiredCount") && dto.getRequiredCount() == null) {
            wrapper.set(Project::getRequiredCount, null);
            clear = true;
        }
        if (present.contains("startDate") && dto.getStartDate() == null) {
            wrapper.set(Project::getStartDate, null);
            clear = true;
        }
        if (present.contains("endDate") && dto.getEndDate() == null) {
            wrapper.set(Project::getEndDate, null);
            clear = true;
        }
        if (present.contains("commercialFlow") && dto.getCommercialFlow() == null) {
            wrapper.set(Project::getCommercialFlow, null);
            clear = true;
        }
        if (present.contains("workLocation") && dto.getWorkLocation() == null) {
            wrapper.set(Project::getWorkLocation, null);
            clear = true;
        }
        if (present.contains("priority") && dto.getPriority() == null) {
            wrapper.set(Project::getPriority, null);
            clear = true;
        }
        if (present.contains("description") && dto.getDescription() == null) {
            wrapper.set(Project::getDescription, null);
            clear = true;
        }
        if (present.contains("remarks") && dto.getRemarks() == null) {
            wrapper.set(Project::getRemarks, null);
            clear = true;
        }
        if (clear) {
            wrapper.setSql("version = COALESCE(version, 0) + 1");
            if (baseMapper.update(null, wrapper) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        }
    }

    private void bindLegalEntity(Project project, Long customerId, Project old) {
        if (legalEntityContextService == null) {
            throw BusinessException.of(503, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        // 顧客tenant不一致・NULL ownershipは fail-closed（法人境界の前に母集団外扱い）。
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Customer customer = customerId == null ? null
                : customerMapper.selectByIdForTenant(customerId, tenantId);
        if (customer == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (customer.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(customer.getLegalEntityId());
        if (old != null) {
            legalEntityContextService.assertSame(old.getLegalEntityId(), customer.getLegalEntityId());
        }
        project.setLegalEntityId(customer.getLegalEntityId());
    }

    private void replaceProjectSkills(Long projectId, List<com.ses.entity.ProjectSkill> skills, String reason) {
        com.ses.entity.Project current = baseMapper.selectByIdForTenant(
                projectId, AccountingTenantContextHolder.requireTenantContext());
        if (current == null || current.getVersion() == null) {
            throw BusinessException.of(404, "error.project.notFound");
        }
        com.ses.dto.skill.SkillReplaceRequest request = new com.ses.dto.skill.SkillReplaceRequest();
        request.setExpectedVersion(current.getVersion());
        request.setReason(reason);
        request.setSkills(skills.stream().map(skill -> {
            com.ses.dto.skill.SkillReplaceRequest.SkillItem item =
                    new com.ses.dto.skill.SkillReplaceRequest.SkillItem();
            item.setSkillId(skill.getSkillId());
            item.setRequiredLevel(skill.getRequiredLevel());
            item.setIsMust(skill.getIsMust());
            return item;
        }).toList());
        projectSkillServiceProvider.ifAvailable(service -> service.replaceSkills(projectId, request));
    }
}
