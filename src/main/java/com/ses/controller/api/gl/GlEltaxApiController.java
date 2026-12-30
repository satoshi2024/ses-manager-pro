package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlEtaxDtos.LocalTaxView;
import com.ses.service.gl.etax.GlEtaxStatementService;
import com.ses.service.gl.eltax.GlEltaxLocalTaxService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 法人住民税・事業税の入力用一覧（AC-16 #1580、段7）。
 * 既存の /api/general-ledger 配下のため、権限（general-ledger.*）と機能スイッチOFF時の404は既存の仕組みに従う。
 */
@RestController
@RequestMapping("/api/general-ledger/eltax")
@RequiredArgsConstructor
public class GlEltaxApiController {

    private final GlEltaxLocalTaxService localTaxService;

    @GetMapping("/local-tax")
    public ApiResult<LocalTaxView> localTax(@RequestParam(required = false) Long legalEntityId,
                                            @RequestParam(required = false) Long periodId) {
        return ApiResult.success(localTaxService.localTax(legalEntityId, periodId));
    }

    @GetMapping("/local-tax/pdf")
    public ResponseEntity<byte[]> localTaxPdf(@RequestParam(required = false) Long legalEntityId,
                                              @RequestParam(required = false) Long periodId) {
        GlEtaxStatementService.ExportFile file = localTaxService.localTaxPdf(legalEntityId, periodId);
        return GlEtaxApiController.file(file.fileName(), "application/pdf", file.content());
    }
}
