package com.ses.controller.api;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.entity.EngineerCareer;
import com.ses.service.EngineerCareerService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/engineers/{engineerId}/careers")
@RequiredArgsConstructor
public class EngineerCareerApiController {

    private final EngineerCareerService engineerCareerService;
    private final com.ses.service.EngineerService engineerService;
    private final com.ses.service.security.DataScopeService dataScopeService;

    @GetMapping
    public ApiResult<List<EngineerCareer>> list(@PathVariable Long engineerId) {
        dataScopeService.assertAllowedEngineer(engineerId);
        LambdaQueryWrapper<EngineerCareer> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(EngineerCareer::getEngineerId, engineerId);
        wrapper.orderByDesc(EngineerCareer::getPeriodFrom);
        return ApiResult.success(engineerCareerService.list(wrapper));
    }

    @GetMapping("/{id}")
    public ApiResult<EngineerCareer> getById(@PathVariable Long engineerId, @PathVariable Long id) {
        dataScopeService.assertAllowedEngineer(engineerId);
        return ApiResult.success(findOwnedOrThrow(engineerId, id));
    }

    @PostMapping
    public ApiResult<Boolean> save(@PathVariable Long engineerId, @Valid @RequestBody EngineerCareer career) {
        dataScopeService.assertAllowedEngineer(engineerId);
        // 無い要員への登録はFK違反（500）ではなく404で断る（#1191。保存側でもロック時に再確認する）。
        if (engineerService.getById(engineerId) == null) {
            throw BusinessException.of(404, "error.engineer.notFound");
        }
        validatePeriod(career);
        normalizePhases(career);
        com.ses.common.util.EntityProtectUtil.protectForCreate(career);
        career.setVersion(null);
        // 要員行ロックの中で保存し、変更申請の承認と直列化する（#1692）。
        return ApiResult.success(engineerCareerService.saveForEngineer(engineerId, career));
    }

    @PutMapping("/{id}")
    public ApiResult<Boolean> update(@PathVariable Long engineerId, @PathVariable Long id, @Valid @RequestBody EngineerCareer career) {
        dataScopeService.assertAllowedEngineer(engineerId);
        // 更新対象が本当にこの要員に属する経歴かを確認する（他要員のIDを指定した書き換えを防止）
        EngineerCareer current = findOwnedOrThrow(engineerId, id);
        // #1696: 編集画面を開いた時の版が必須。未送信は400、古い版は409。
        if (career.getVersion() == null || career.getVersion() < 0) {
            throw BusinessException.of(400, "error.common.versionRequired");
        }
        if (!career.getVersion().equals(current.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        validatePeriod(career);
        normalizePhases(career);
        // 所有確認と更新は要員行ロックの中で行う（#1692。他要員のID指定の書き換え防止も含む）。
        boolean success = engineerCareerService.updateForEngineer(engineerId, id, career);
        if (!success) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        return ApiResult.success(true);
    }

    @DeleteMapping("/{id}")
    public ApiResult<Boolean> delete(@PathVariable Long engineerId, @PathVariable Long id) {
        dataScopeService.assertAllowedEngineer(engineerId);
        // 所有確認と削除は要員行ロックの中で行う（#1692）。
        boolean success = engineerCareerService.removeForEngineer(engineerId, id);
        if (!success) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        return ApiResult.success(true);
    }

    /**
     * 指定IDの経歴が指定要員に属することを確認して返す。属さない/存在しない場合は例外を投げる。
     * URLパスの engineerId とは無関係な他要員の経歴レコードを id 指定だけで
     * 更新・削除できてしまう不備（IDOR）を防ぐためのガード。
     */
    private EngineerCareer findOwnedOrThrow(Long engineerId, Long id) {
        EngineerCareer career = engineerCareerService.getById(id);
        if (career == null || !career.getEngineerId().equals(engineerId)) {
            throw BusinessException.of(404, "error.engineerCareer.notFound");
        }
        return career;
    }

    /**
     * 担当工程を正規コードのカンマ区切りへ寄せる（日本語表記・範囲表記も受ける。#830）。
     * 空文字は「工程なし」の明示として残す（null では既存値を消せないため）。
     */
    private void normalizePhases(EngineerCareer career) {
        if (career.getPhases() != null) {
            String normalized = com.ses.dto.skillsheet.CareerPhases.normalize(career.getPhases());
            career.setPhases(normalized != null ? normalized : "");
        }
    }

    private void validatePeriod(EngineerCareer career) {
        if (career.getPeriodTo() != null && career.getPeriodFrom() != null && career.getPeriodTo().isBefore(career.getPeriodFrom())) {
            throw BusinessException.of("error.engineerCareer.endDateInvalid");
        }
    }
}




