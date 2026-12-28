package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.CorrelationContext;
import com.ses.common.util.LogRedaction;
import com.ses.entity.Customer;
import com.ses.entity.Invoice;
import com.ses.service.invoice.InvoiceDeliveryDispatcher;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

/**
 * 請求書の送付（請求書一覧の「請求書送付」）。顧客の送付方法（EMAIL・PDF）に従って送付する。
 *
 * <p>URL は以前の電子インボイス（JP PINT・Peppol）の時の {@code /api/digital-invoices} のまま残す
 * （メニューの権限 {@code digital-invoice} と、ロールへの割当てをそのまま使うため）。Peppol の送信・受信・
 * 送信状況・取消・XML は削除した。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/digital-invoices")
@RequiredArgsConstructor
public class InvoiceDeliveryApiController {

    private final InvoiceDeliveryDispatcher deliveryDispatcher;
    private final DataScopeService dataScopeService;
    private final OrganizationScopeService organizationScopeService;
    private final com.ses.service.InvoiceService invoiceService;

    @GetMapping("/preview/{invoiceId}")
    public ApiResult<Map<String, Object>> previewDelivery(@PathVariable Long invoiceId) {
        CorrelationContext.put(CorrelationContext.INVOICE_ID, invoiceId);
        try {
            Invoice invoice = deliveryDispatcher.requireScopedInvoice(invoiceId);
            // 組織範囲外の請求書は詳細と同じ404（#1541）。tenant・法人・担当顧客だけでは
            // マネージャーが別部の請求書を顧客へ送付できてしまう。
            organizationScopeService.assertInvoiceInOrganizationScope(invoice.getId(), invoice.getBillingMonth());
            // 担当顧客の確認は営業だけ（詳細と同じ）。マネージャーは上の請求月時点の判定で決まり、
            // 今日時点の顧客範囲を重ねると、異動後に詳細は開ける過去の請求書を再送できなくなる。
            if (dataScopeService.isSalesDataScoped()) {
                dataScopeService.assertAllowedCustomer(invoice.getCustomerId());
            }
            Customer customer = deliveryDispatcher.requireCustomer(invoice.getCustomerId());

            Map<String, Object> result = new HashMap<>();
            result.put("invoiceId", invoice.getId());
            result.put("deliveryPreference", customer.getDeliveryPreference());
            result.put("canSend", true);
            // 登録番号未設定の警告（#824）。適格請求書にならない旨を出すが送付は止めない。
            result.put("warnings", invoiceService.deliveryWarnings(invoiceId));
            return ApiResult.success(result);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            CorrelationContext.put(CorrelationContext.ERROR_CODE, "PREVIEW_FAILED");
            CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "SYSTEM");
            log.warn("請求書送付のプレビューに失敗: invoiceId={} errorCode={} exceptionClass={} detail={}",
                    invoiceId, "PREVIEW_FAILED", LogRedaction.exceptionType(e), LogRedaction.safeThrowableSummary(e));
            throw BusinessException.of(500, "error.invoice.previewFailed");
        }
    }

    @PostMapping("/dispatch/{invoiceId}")
    public ApiResult<Void> dispatchInvoice(@PathVariable Long invoiceId) {
        CorrelationContext.put(CorrelationContext.INVOICE_ID, invoiceId);
        try {
            Invoice invoice = deliveryDispatcher.requireScopedInvoice(invoiceId);
            // 組織範囲外の請求書は詳細と同じ404（#1541）。tenant・法人・担当顧客だけでは
            // マネージャーが別部の請求書を顧客へ送付できてしまう。
            organizationScopeService.assertInvoiceInOrganizationScope(invoice.getId(), invoice.getBillingMonth());
            // 担当顧客の確認は営業だけ（詳細と同じ）。マネージャーは上の請求月時点の判定で決まり、
            // 今日時点の顧客範囲を重ねると、異動後に詳細は開ける過去の請求書を再送できなくなる。
            if (dataScopeService.isSalesDataScoped()) {
                dataScopeService.assertAllowedCustomer(invoice.getCustomerId());
            }
            // メール以外の顧客では送付処理が何もせず終わる。送れたと誤解させないよう断る（#1266）。
            deliveryDispatcher.assertMailDelivery(invoice.getCustomerId());
            deliveryDispatcher.dispatch(invoiceId, invoice.getCustomerId());
            return ApiResult.success(null);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            CorrelationContext.put(CorrelationContext.ERROR_CODE, "DISPATCH_FAILED");
            CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "SYSTEM");
            log.warn("請求書の送付に失敗: invoiceId={} errorCode={} exceptionClass={} detail={}",
                    invoiceId, "DISPATCH_FAILED", LogRedaction.exceptionType(e), LogRedaction.safeThrowableSummary(e));
            throw BusinessException.of(500, "error.invoice.dispatchFailed");
        }
    }
}
