package com.ses.service.report.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.report.ReportSectionKey;
import com.ses.dto.report.ReportTemplateVersionCreateRequest;
import com.ses.entity.ReportTemplate;
import com.ses.entity.ReportTemplateVersion;
import com.ses.mapper.ReportTemplateMapper;
import com.ses.mapper.ReportTemplateVersionMapper;
import com.ses.service.report.ReportTemplateService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** template/versionを明示的な版として保存し、公開後は変更しない。 */
@Service
@RequiredArgsConstructor
public class ReportTemplateServiceImpl implements ReportTemplateService {

    private static final String DEFAULT_TIMEZONE = "Asia/Tokyo";
    private final ReportTemplateMapper templateMapper;
    private final ReportTemplateVersionMapper versionMapper;
    private final ObjectMapper objectMapper;

    @Override
    public List<ReportTemplate> listTemplates() {
        String tenantId = currentTenant();
        List<ReportTemplate> templates = templateMapper.selectList(new QueryWrapper<ReportTemplate>()
                .eq("tenant_id", tenantId).orderByAsc("id"));
        // 公開済みversionがあるテンプレートは利用中（ACTIVE）として表示する。
        // 旧データでstatusがDRAFTのまま残っていても、使えないテンプレートに見せない（#369）。
        java.util.Set<Long> publishedTemplateIds = versionMapper.selectList(
                        new QueryWrapper<ReportTemplateVersion>()
                                .eq("tenant_id", tenantId).eq("status", "PUBLISHED")
                                .select("template_id"))
                .stream().map(ReportTemplateVersion::getTemplateId)
                .collect(java.util.stream.Collectors.toSet());
        templates.forEach(template -> {
            if (publishedTemplateIds.contains(template.getId())) {
                template.setStatus("ACTIVE");
            }
        });
        return templates;
    }

    @Override
    public List<ReportTemplateVersion> listVersions(Long templateId) {
        String tenantId = currentTenant();
        return versionMapper.selectList(new QueryWrapper<ReportTemplateVersion>()
                .eq("tenant_id", tenantId).eq("template_id", templateId)
                .orderByDesc("version_no"));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ReportTemplate createTemplate(String key, String name) {
        String tenantId = currentTenant();
        if (key == null || key.isBlank() || name == null || name.isBlank()) {
            throw BusinessException.of(400, "error.managementReport.templateInvalid");
        }
        if (templateMapper.selectOne(new QueryWrapper<ReportTemplate>()
                .eq("tenant_id", tenantId).eq("template_key", key)) != null) {
            throw BusinessException.of(409, "error.managementReport.templateDuplicated");
        }
        ReportTemplate template = new ReportTemplate();
        template.setTenantId(tenantId);
        template.setTemplateKey(key.trim());
        template.setTemplateName(name.trim());
        template.setStatus("DRAFT");
        template.setCreatedBy(SecurityUtils.currentUserId());
        template.setUpdatedBy(SecurityUtils.currentUserId());
        templateMapper.insert(template);
        return template;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ReportTemplateVersion createVersion(Long templateId, ReportTemplateVersionCreateRequest request) {
        String tenantId = currentTenant();
        ReportTemplate template = templateMapper.selectOne(new QueryWrapper<ReportTemplate>()
                .eq("tenant_id", tenantId).eq("id", templateId));
        if (template == null) {
            throw BusinessException.of(404, "error.managementReport.templateNotFound");
        }
        int nextVersion = versionMapper.selectList(new QueryWrapper<ReportTemplateVersion>()
                        .eq("tenant_id", tenantId).eq("template_id", templateId))
                .stream().map(ReportTemplateVersion::getVersionNo)
                .filter(java.util.Objects::nonNull).mapToInt(Integer::intValue).max().orElse(0) + 1;
        ReportTemplateVersion version = new ReportTemplateVersion();
        version.setTenantId(tenantId);
        version.setTemplateId(templateId);
        version.setVersionNo(nextVersion);
        version.setStatus("DRAFT");
        version.setSectionConfigJson(defaultIfBlank(request == null ? null : request.getSectionConfigJson(),
                defaultSectionsJson()));
        version.setFormatConfigJson(defaultIfBlank(request == null ? null : request.getFormatConfigJson(),
                "{\"formats\":[\"PDF\",\"XLSX\",\"CSV\"]}"));
        version.setRecipientConfigJson(defaultIfBlank(request == null ? null : request.getRecipientConfigJson(),
                "{\"roles\":[\"管理者\",\"マネージャー\"]}"));
        version.setScopeConfigJson(defaultIfBlank(request == null ? null : request.getScopeConfigJson(),
                "{\"ownerType\":\"CURRENT_USER_SCOPE\"}"));
        version.setTimezoneId(request != null && request.getTimezoneId() != null
                && !request.getTimezoneId().isBlank() ? request.getTimezoneId() : DEFAULT_TIMEZONE);
        version.setRetentionYears(request != null && request.getRetentionYears() != null
                ? request.getRetentionYears() : 7);
        if (!DEFAULT_TIMEZONE.equals(version.getTimezoneId()) || version.getRetentionYears() != 7) {
            throw BusinessException.of(400, "error.managementReport.policyFixed");
        }
        validateVersionConfig(version);
        version.setCreatedBy(SecurityUtils.currentUserId());
        versionMapper.insert(version);
        return version;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ReportTemplateVersion updateVersion(Long versionId, ReportTemplateVersionCreateRequest request) {
        String tenantId = currentTenant();
        ReportTemplateVersion version = versionMapper.selectOne(new QueryWrapper<ReportTemplateVersion>()
                .eq("tenant_id", tenantId).eq("id", versionId));
        if (version == null) {
            throw BusinessException.of(404, "error.managementReport.templateVersionNotFound");
        }
        if (!"DRAFT".equals(version.getStatus())) {
            throw BusinessException.of(409, "error.managementReport.publishedVersionImmutable");
        }
        if (request == null) {
            throw BusinessException.of(400, "error.managementReport.templateVersionInvalid");
        }
        if (request.getSectionConfigJson() != null && !request.getSectionConfigJson().isBlank()) {
            version.setSectionConfigJson(request.getSectionConfigJson().trim());
        }
        if (request.getFormatConfigJson() != null && !request.getFormatConfigJson().isBlank()) {
            version.setFormatConfigJson(request.getFormatConfigJson().trim());
        }
        if (request.getRecipientConfigJson() != null && !request.getRecipientConfigJson().isBlank()) {
            version.setRecipientConfigJson(request.getRecipientConfigJson().trim());
        }
        if (request.getScopeConfigJson() != null && !request.getScopeConfigJson().isBlank()) {
            version.setScopeConfigJson(request.getScopeConfigJson().trim());
        }
        if (request.getTimezoneId() != null && !request.getTimezoneId().isBlank()) {
            version.setTimezoneId(request.getTimezoneId().trim());
        }
        if (request.getRetentionYears() != null) {
            version.setRetentionYears(request.getRetentionYears());
        }
        if (!DEFAULT_TIMEZONE.equals(version.getTimezoneId()) || version.getRetentionYears() == null
                || version.getRetentionYears() != 7) {
            throw BusinessException.of(400, "error.managementReport.policyFixed");
        }
        validateVersionConfig(version);
        int updated = versionMapper.update(version, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ReportTemplateVersion>()
                .eq("tenant_id", tenantId).eq("id", versionId));
        if (updated == 0) {
            throw BusinessException.of(404, "error.managementReport.templateVersionNotFound");
        }
        return version;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ReportTemplateVersion publishVersion(Long versionId) {
        String tenantId = currentTenant();
        ReportTemplateVersion version = versionMapper.selectOne(new QueryWrapper<ReportTemplateVersion>()
                .eq("tenant_id", tenantId).eq("id", versionId));
        if (version == null) {
            throw BusinessException.of(404, "error.managementReport.templateVersionNotFound");
        }
        // 公開前に設定を検証する。誤った版を公開して前版をARCHIVEDにしない（#365）。
        validateVersionConfig(version);
        versionMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ReportTemplateVersion>()
                .eq("tenant_id", tenantId).eq("template_id", version.getTemplateId()).eq("status", "PUBLISHED")
                .set("status", "ARCHIVED"));
        version.setStatus("PUBLISHED");
        version.setPublishedAt(LocalDateTime.now(java.time.ZoneId.of(DEFAULT_TIMEZONE)));
        int updated = versionMapper.update(version, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ReportTemplateVersion>()
                .eq("tenant_id", tenantId).eq("id", versionId));
        if (updated == 0) {
            throw BusinessException.of(404, "error.managementReport.templateVersionNotFound");
        }
        // 公開済みversionを持つテンプレートは利用中（ACTIVE）にする（#369）。
        templateMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ReportTemplate>()
                .eq("tenant_id", tenantId).eq("id", version.getTemplateId())
                .set("status", "ACTIVE")
                .set("updated_by", SecurityUtils.currentUserId()));
        return version;
    }

    @Override
    public ReportTemplateVersion getPublishedVersion(Long versionId) {
        String tenantId = currentTenant();
        ReportTemplateVersion version = versionMapper.selectOne(new QueryWrapper<ReportTemplateVersion>()
                .eq("tenant_id", tenantId).eq("id", versionId));
        if (version == null || !"PUBLISHED".equals(version.getStatus())) {
            throw BusinessException.of(404, "error.managementReport.templateVersionNotFound");
        }
        return version;
    }

    /**
     * section/recipient等の設定JSONを保存・公開時点で検証する（#365）。
     * 生成時まで誤りが分からないと、公開済み前版をARCHIVEDにした後に生成が失敗する。
     * 判定は生成時（readSectionKeys / recipient preview）と同じ受入範囲に合わせる。
     */
    private void validateVersionConfig(ReportTemplateVersion version) {
        validateSectionConfig(version.getSectionConfigJson());
        validateRecipientConfig(version.getRecipientConfigJson());
        validateFormatConfig(version.getFormatConfigJson());
        validateScopeConfig(version.getScopeConfigJson());
    }

    private void validateSectionConfig(String json) {
        JsonNode root = parseConfig(json, "error.managementReport.sectionConfigInvalid");
        JsonNode sections = root.isArray() ? root : root.path("sections");
        if (!sections.isArray() || sections.isEmpty()) {
            throw BusinessException.of(400, "error.managementReport.sectionConfigInvalid");
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (JsonNode node : sections) {
            String key = node.isTextual() ? node.asText() : node.path("sectionKey").asText(null);
            if (key == null || !ReportSectionKey.DEFAULT_ORDER.contains(key) || !seen.add(key)) {
                throw BusinessException.of(400, "error.managementReport.sectionConfigInvalid");
            }
        }
    }

    private void validateRecipientConfig(String json) {
        JsonNode root = parseConfig(json, "error.managementReport.recipientConfigInvalid");
        if (!root.isObject()) {
            throw BusinessException.of(400, "error.managementReport.recipientConfigInvalid");
        }
        boolean rolesConfigured = root.has("roles");
        boolean userIdsConfigured = root.has("userIds");
        if (rolesConfigured) {
            JsonNode roles = root.path("roles");
            if (!roles.isArray() || roles.isEmpty()) {
                throw BusinessException.of(400, "error.managementReport.recipientConfigInvalid");
            }
            for (JsonNode role : roles) {
                if (!role.isTextual()
                        || !("管理者".equals(role.asText()) || "マネージャー".equals(role.asText()))) {
                    throw BusinessException.of(400, "error.managementReport.recipientConfigInvalid");
                }
            }
        }
        if (userIdsConfigured) {
            JsonNode userIds = root.path("userIds");
            if (!userIds.isArray() || userIds.isEmpty()) {
                throw BusinessException.of(400, "error.managementReport.recipientConfigInvalid");
            }
            for (JsonNode userId : userIds) {
                if (!userId.isIntegralNumber() || userId.asLong() <= 0) {
                    throw BusinessException.of(400, "error.managementReport.recipientConfigInvalid");
                }
            }
        }
        if (!rolesConfigured && !userIdsConfigured && !root.isEmpty()) {
            throw BusinessException.of(400, "error.managementReport.recipientConfigInvalid");
        }
    }

    private void validateFormatConfig(String json) {
        JsonNode root = parseConfig(json, "error.managementReport.formatInvalid");
        JsonNode formats = root.path("formats");
        if (!formats.isArray() || formats.isEmpty()) {
            throw BusinessException.of(400, "error.managementReport.formatInvalid");
        }
        for (JsonNode format : formats) {
            if (!format.isTextual()
                    || !List.of("PDF", "XLSX", "CSV").contains(format.asText())) {
                throw BusinessException.of(400, "error.managementReport.formatInvalid");
            }
        }
    }

    private void validateScopeConfig(String json) {
        JsonNode root = parseConfig(json, "error.managementReport.templateVersionInvalid");
        if (!root.isObject()) {
            throw BusinessException.of(400, "error.managementReport.templateVersionInvalid");
        }
    }

    private JsonNode parseConfig(String json, String errorKey) {
        if (json == null || json.isBlank()) {
            throw BusinessException.of(400, errorKey);
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            throw BusinessException.of(400, errorKey);
        }
    }

    private String currentTenant() {
        return com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
    }

    private String defaultSectionsJson() {
        return toJson(Map.of("sections", ReportSectionKey.DEFAULT_ORDER));
    }

    private String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw BusinessException.of(500, "error.managementReport.serializationFailed");
        }
    }
}
