package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.common.OptionDto;
import com.ses.dto.dispatch.DispatchOfficeSaveRequest;
import com.ses.entity.DispatchOffice;
import com.ses.service.DispatchOfficeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 派遣元事業所API（#1020「派遣管理」の最初のタブ）。
 * 到達可否はmenu・action権限（dispatch-management.*）とserviceのrole確認の両方で決まる。
 * 管理者とHRだけが読み書きでき、マネージャー・営業・要員は403。
 */
@RestController
@RequestMapping("/api/dispatch-management")
@RequiredArgsConstructor
public class DispatchOfficeApiController {

    private final DispatchOfficeService dispatchOfficeService;

    @GetMapping("/legal-entities")
    public ApiResult<List<OptionDto>> listLegalEntities() {
        return ApiResult.success(dispatchOfficeService.listLegalEntities());
    }

    @GetMapping("/offices")
    public ApiResult<List<DispatchOffice>> listOffices() {
        return ApiResult.success(dispatchOfficeService.listOffices());
    }

    @PostMapping("/offices")
    public ApiResult<DispatchOffice> createOffice(@Valid @RequestBody DispatchOfficeSaveRequest request) {
        return ApiResult.success(dispatchOfficeService.createOffice(request));
    }

    @PutMapping("/offices/{id}")
    public ApiResult<DispatchOffice> updateOffice(@PathVariable Long id,
                                                  @Valid @RequestBody DispatchOfficeSaveRequest request) {
        return ApiResult.success(dispatchOfficeService.updateOffice(id, request));
    }

    @DeleteMapping("/offices/{id}")
    public ApiResult<Boolean> deleteOffice(@PathVariable Long id,
                                           @RequestParam(required = false) Integer version) {
        dispatchOfficeService.deleteOffice(id, version);
        return ApiResult.success(true);
    }
}
