package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.customer.CustomerContactDto;
import com.ses.dto.customer.CustomerContactSaveRequest;
import com.ses.service.CustomerContactService;
import com.ses.common.util.CsvUtils;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/** 顧客担当者API。画面・CSVとも本APIの公開DTOを使用する。 */
@RestController
@RequestMapping("/api/customers/{customerId}/contacts")
@RequiredArgsConstructor
public class CustomerContactApiController {
    private final CustomerContactService customerContactService;

    /** CSV見出し・状態表示名を表示言語で出す（#1009）。未配線sliceでは画面の日本語表示名。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;

    @GetMapping
    public ApiResult<List<CustomerContactDto>> list(
            @PathVariable Long customerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return ApiResult.success(customerContactService.list(customerId, asOf));
    }

    @GetMapping("/duplicates")
    public ApiResult<List<CustomerContactDto>> duplicates(
            @PathVariable Long customerId,
            @RequestParam(required = false) String email,
            @RequestParam(required = false) String phone,
            @RequestParam(required = false) Long excludeId) {
        return ApiResult.success(customerContactService.duplicateCandidates(customerId, email, phone, excludeId));
    }

    @GetMapping("/recipients")
    public ApiResult<List<CustomerContactDto>> recipients(
            @PathVariable Long customerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(required = false) String role) {
        return ApiResult.success(customerContactService.recipientCandidates(customerId, asOf, role));
    }

    @PostMapping
    public ApiResult<CustomerContactDto> create(@PathVariable Long customerId,
                                                 @Valid @RequestBody CustomerContactSaveRequest request) {
        return ApiResult.success(customerContactService.create(customerId, request));
    }

    @PutMapping("/{contactId}")
    public ApiResult<CustomerContactDto> update(@PathVariable Long customerId,
                                                 @PathVariable Long contactId,
                                                 @Valid @RequestBody CustomerContactSaveRequest request) {
        return ApiResult.success(customerContactService.update(customerId, contactId, request));
    }

    @PutMapping("/{contactId}/retire")
    public ApiResult<CustomerContactDto> retire(@PathVariable Long customerId,
                                                 @PathVariable Long contactId,
                                                 @RequestParam(required = false)
                                                 @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate validTo,
                                                 @RequestParam Integer version) {
        return ApiResult.success(customerContactService.retire(customerId, contactId, validTo, version));
    }

    /** 画面と同じDTO・マスク規則で担当者CSVを出力する（R1.4）。 */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(
            @PathVariable Long customerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        List<CustomerContactDto> contacts = customerContactService.list(customerId, asOf);
        StringBuilder csv = new StringBuilder(CsvUtils.UTF8_BOM);
        // 見出し・状態・主担当は顧客詳細画面と同じ表示名で出す（#1009）。
        CsvUtils.appendLine(csv, message("common.id", "ID"),
                message("customer.contacts.name", "氏名"),
                message("customer.contacts.csv.department", "部署"),
                message("customer.contacts.position", "役職"),
                message("customer.contacts.email", "メール"),
                message("customer.contacts.phone", "電話"),
                message("customer.contacts.primary", "主担当"),
                message("customer.contacts.validFrom", "有効開始日"),
                message("customer.contacts.validTo", "有効終了日"),
                message("customer.contacts.status", "状態"));
        for (CustomerContactDto c : contacts) {
            CsvUtils.appendLine(csv, value(c.getId()), c.getName(), c.getDepartment(), c.getPosition(),
                    c.getEmail(), c.getPhone(),
                    c.getPrimaryFlag() != null && c.getPrimaryFlag() == 1
                            ? message("common.yes", "はい") : message("common.no", "いいえ"),
                    value(c.getValidFrom()), value(c.getValidTo()), statusLabel(c.getStatus()));
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("customer-contacts.csv", StandardCharsets.UTF_8).build().toString())
                .body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    private String message(String key, String japaneseDefault) {
        return messageSource == null ? japaneseDefault
                : messageSource.getMessage(key, null, japaneseDefault,
                        org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    /** 顧客詳細画面（SES.i18n.e customerContactStatus）と同じ表示名。未知はそのまま。 */
    private String statusLabel(String status) {
        if (status == null || status.isBlank()) return "";
        return switch (status) {
            case "有効" -> message("enum.customerContactStatus.active", "有効");
            case "退職" -> message("enum.customerContactStatus.retired", "退職");
            case "異動" -> message("enum.customerContactStatus.transferred", "異動");
            default -> status;
        };
    }

    private String value(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

}
