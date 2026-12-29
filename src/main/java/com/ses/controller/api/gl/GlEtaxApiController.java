package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlEtaxDtos.CodeSearchResult;
import com.ses.dto.gl.GlEtaxDtos.MappingDefaultsRequest;
import com.ses.dto.gl.GlEtaxDtos.MappingRow;
import com.ses.dto.gl.GlEtaxDtos.MappingSaveRequest;
import com.ses.dto.gl.GlEtaxDtos.Overview;
import com.ses.dto.gl.GlEtaxDtos.StatementCheck;
import com.ses.service.gl.etax.GlEtaxStatementService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** 電子申告用のファイル: 財務諸表CSV（AC-13 #1577）API。 */
@RestController
@RequestMapping("/api/general-ledger/etax")
@RequiredArgsConstructor
public class GlEtaxApiController {

    private final GlEtaxStatementService statementService;

    @GetMapping
    public ApiResult<Overview> overview(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(statementService.overview(legalEntityId));
    }

    @GetMapping("/codes")
    public ApiResult<CodeSearchResult> codes(@RequestParam(required = false) String statementType,
                                             @RequestParam(required = false) String q) {
        return ApiResult.success(statementService.searchCodes(statementType, q));
    }

    @GetMapping("/mapping")
    public ApiResult<List<MappingRow>> mapping(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(statementService.mapping(legalEntityId));
    }

    @PutMapping("/mapping/{accountId}")
    public ApiResult<MappingRow> saveMapping(@PathVariable Long accountId,
                                             @Valid @RequestBody MappingSaveRequest request) {
        return ApiResult.success(statementService.saveMapping(accountId, request));
    }

    @PostMapping("/mapping/defaults")
    public ApiResult<Integer> applyDefaults(@Valid @RequestBody MappingDefaultsRequest request) {
        return ApiResult.success(statementService.applyDefaults(request.getLegalEntityId()));
    }

    @GetMapping("/statements/{statementId}/check")
    public ApiResult<StatementCheck> check(@PathVariable Long statementId,
                                           @RequestParam(defaultValue = "false") boolean renew) {
        return ApiResult.success(statementService.check(statementId, renew));
    }

    @GetMapping("/statements/{statementId}/download")
    public ResponseEntity<byte[]> download(@PathVariable Long statementId,
                                           @RequestParam(defaultValue = "ALL") String target,
                                           @RequestParam(defaultValue = "false") boolean renew) {
        GlEtaxStatementService.ExportFile file = statementService.export(statementId, target, renew);
        return file(file.fileName(), "text/csv; charset=Shift_JIS", file.content());
    }

    static ResponseEntity<byte[]> file(String name, String contentType, byte[] content) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_TYPE, contentType)
                .body(content);
    }
}
