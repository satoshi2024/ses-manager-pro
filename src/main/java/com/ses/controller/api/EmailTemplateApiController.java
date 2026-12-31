package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.mail.EmailTemplateSaveDto;
import com.ses.entity.EmailTemplate;
import com.ses.service.EmailTemplateService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * メールテンプレートAPIコントローラー
 */
@RestController
@RequestMapping("/api/email-templates")
@RequiredArgsConstructor
public class EmailTemplateApiController {

    private final EmailTemplateService emailTemplateService;

    /**
     * 全てのテンプレートを取得する
     */
    @GetMapping
    public ApiResult<List<EmailTemplate>> getAllTemplates() {
        return ApiResult.success(emailTemplateService.list());
    }

    /**
     * IDでテンプレートを取得する
     */
    @GetMapping("/{id}")
    public ApiResult<EmailTemplate> getTemplateById(@PathVariable Long id) {
        var entity = emailTemplateService.getById(id);
        if (entity == null) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        return ApiResult.success(entity);
    }

    /**
     * テンプレートを作成する
     */
    @PostMapping
    public ApiResult<Boolean> createTemplate(@Valid @RequestBody EmailTemplateSaveDto dto) {
        // #1172: 未知変数・閉じていない波括弧は保存時点で弾く（そのまま客先へ送られるため）
        com.ses.common.util.EmailTemplateVariables.validate(dto.getSubjectTemplate(), dto.getBodyTemplate());
        EmailTemplate emailTemplate = new EmailTemplate();
        org.springframework.beans.BeanUtils.copyProperties(dto, emailTemplate);
        com.ses.common.util.EntityProtectUtil.protectForCreate(emailTemplate);
        emailTemplate.setVersion(null);
        return ApiResult.success(emailTemplateService.save(emailTemplate));
    }

    /**
     * テンプレートを更新する
     */
    @PutMapping("/{id}")
    public ApiResult<Boolean> updateTemplate(@PathVariable Long id, @Valid @RequestBody EmailTemplateSaveDto dto) {
        com.ses.common.util.EmailTemplateVariables.validate(dto.getSubjectTemplate(), dto.getBodyTemplate());
        // #1696: 編集画面を開いた時の版が必須。未送信は400、古い版は409。
        if (dto.getVersion() == null || dto.getVersion() < 0) {
            throw com.ses.common.exception.BusinessException.of(400, "error.common.versionRequired");
        }
        EmailTemplate current = emailTemplateService.getById(id);
        if (current == null) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        if (!dto.getVersion().equals(current.getVersion())) {
            throw com.ses.common.exception.BusinessException.of(409, "error.common.optimisticLock");
        }
        EmailTemplate emailTemplate = new EmailTemplate();
        org.springframework.beans.BeanUtils.copyProperties(dto, emailTemplate);
        emailTemplate.setId(id);
        if (!emailTemplateService.updateById(emailTemplate)) {
            throw com.ses.common.exception.BusinessException.of(409, "error.common.optimisticLock");
        }
        return ApiResult.success(true);
    }

    /**
     * テンプレートを削除する
     */
    @DeleteMapping("/{id}")
    public ApiResult<Boolean> deleteTemplate(@PathVariable Long id) {
        boolean success = emailTemplateService.removeById(id);
        if (!success) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        return ApiResult.success(true);
    }
}
