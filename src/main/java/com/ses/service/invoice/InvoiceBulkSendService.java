package com.ses.service.invoice;

import com.ses.common.exception.BusinessException;
import com.ses.common.exception.SafeErrorPolicy;
import com.ses.common.util.LogRedaction;
import com.ses.dto.invoice.InvoiceBulkSendDtos.PreviewRow;
import com.ses.dto.invoice.InvoiceBulkSendDtos.ResultRow;
import com.ses.dto.invoice.InvoiceBulkSendDtos.Target;
import com.ses.entity.Customer;
import com.ses.entity.Invoice;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.InvoiceService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 請求書の一括送付（#1867）。
 *
 * <p>1枚ずつの送付と同じく、ここでは顧客へメールを送らず、送付の承認（invoice.send）を請求書ごとに申請する。
 * メールは、承認が済んだ請求書ごとに {@code InvoiceApprovalAdapter} が送る。1枚ごとに別の transaction にし、
 * 1枚が申請できなくても、ほかの請求書は続ける。申請中・送付済みの請求書は何もしないため、
 * 2回押しても、やり直しても、同じ請求書が2回送られることはない。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InvoiceBulkSendService {

    private static final String REQUEST_TYPE = "invoice.send";
    private static final String TARGET_TYPE = "INVOICE";
    private static final String SENT = "送付済";

    private final InvoiceMapper invoiceMapper;
    private final InvoiceService invoiceService;
    private final InvoiceDeliveryDispatcher deliveryDispatcher;
    private final ApprovalRequestMapper approvalRequestMapper;
    private final ApprovalTargetAdapterRegistry approvalRegistry;
    private final OrganizationScopeService organizationScopeService;
    private final DataScopeService dataScopeService;
    private final PlatformTransactionManager transactionManager;
    private final MessageSource messageSource;

    /** 送付の前の確認。送れない請求書も、理由を付けて返す。 */
    public List<PreviewRow> preview(List<Long> invoiceIds) {
        List<PreviewRow> rows = new ArrayList<>();
        for (Long id : new LinkedHashSet<>(invoiceIds)) {
            PreviewRow row = new PreviewRow();
            row.setInvoiceId(id);
            try {
                Invoice invoice = requireVisible(invoiceMapper.selectById(id));
                row.setVersion(invoice.getVersion());
                row.setInvoiceNo(invoice.getInvoiceNo());
                row.setTotal(invoice.getTotal());
                Customer customer = deliveryDispatcher.requireCustomer(invoice.getCustomerId());
                row.setCustomerName(customer.getCompanyName());
                row.setEmail(InvoiceDeliveryDispatcher.isMailDelivery(customer));
                assertNotHandled(invoice);
                row.setWarnings(invoiceService.deliveryWarnings(id));
                row.setRecipient(assertSendable(invoice, customer));
                row.setSendable(true);
            } catch (BusinessException e) {
                row.setReason(message(e));
            } catch (RuntimeException e) {
                row.setReason(unexpected(id, e));
            }
            rows.add(row);
        }
        return rows;
    }

    /** 請求書ごとに送付を申請する。結果は渡した順に1枚1行で返す。 */
    public List<ResultRow> send(List<Target> targets) {
        Map<Long, Target> unique = new LinkedHashMap<>();
        targets.forEach(target -> unique.putIfAbsent(target.getInvoiceId(), target));
        List<ResultRow> rows = new ArrayList<>();
        for (Target target : unique.values()) {
            ResultRow row = new ResultRow();
            row.setInvoiceId(target.getInvoiceId());
            try {
                TransactionTemplate tx = new TransactionTemplate(transactionManager);
                tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                tx.executeWithoutResult(status -> requestOne(target, row));
                row.setStatus(ResultRow.REQUESTED);
            } catch (AlreadyHandledException e) {
                row.setStatus(ResultRow.SKIPPED);
                row.setReason(message(e));
            } catch (BusinessException e) {
                row.setStatus(ResultRow.FAILED);
                row.setReason(message(e));
            } catch (RuntimeException e) {
                row.setStatus(ResultRow.FAILED);
                row.setReason(unexpected(target.getInvoiceId(), e));
            }
            rows.add(row);
        }
        return rows;
    }

    private void requestOne(Target target, ResultRow row) {
        // 先に請求書の行を押さえる。同時に2回押された時、後の方は先の申請が終わった状態を見る。
        Invoice invoice = requireVisible(invoiceMapper.selectByIdForUpdate(target.getInvoiceId()));
        row.setInvoiceNo(invoice.getInvoiceNo());
        assertNotHandled(invoice);
        // 確認の後に金額などが直されていれば、見ていない内容を送らない。
        if (!Objects.equals(invoice.getVersion(), target.getVersion())) {
            throw BusinessException.of(409, "error.invoice.bulkSend.changed");
        }
        assertSendable(invoice, deliveryDispatcher.requireCustomer(invoice.getCustomerId()));
        // 1枚ずつの送付（InvoiceApiController#changeStatus）と同じ内容で申請し、二重申請の判定も共有する。
        Map<String, Object> command = new LinkedHashMap<>();
        command.put("operation", "send");
        command.put("status", SENT);
        command.put("paidDate", null);
        approvalRegistry.request(REQUEST_TYPE, TARGET_TYPE, invoice.getId(), command);
    }

    /** 1枚ずつの操作と同じ範囲の確認。見えない請求書は、無い請求書と同じ扱いにする。 */
    private Invoice requireVisible(Invoice invoice) {
        if (invoice == null) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }
        try {
            organizationScopeService.assertInvoiceInOrganizationScope(invoice.getId(), invoice.getBillingMonth());
            if (dataScopeService.isSalesDataScoped()) {
                dataScopeService.assertAllowedCustomer(invoice.getCustomerId());
            }
            invoiceService.assertAccessibleLegalEntity(invoice.getId());
        } catch (BusinessException e) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }
        return invoice;
    }

    private void assertNotHandled(Invoice invoice) {
        if (!"未送付".equals(invoice.getStatus())) {
            throw new AlreadyHandledException("error.invoice.bulkSend.alreadySent");
        }
        if (!approvalRequestMapper.selectActiveByOperation(AccountingTenantContextHolder.requireTenantContext(),
                REQUEST_TYPE, TARGET_TYPE, invoice.getId()).isEmpty()) {
            throw new AlreadyHandledException("error.invoice.bulkSend.alreadyRequested");
        }
    }

    /** 申請できることを確かめ、メールで送る顧客なら宛先を返す。宛先が無いと承認の時に必ず失敗する。 */
    private String assertSendable(Invoice invoice, Customer customer) {
        invoiceService.validateApprovalRequest(invoice.getId(), "send", SENT);
        return InvoiceDeliveryDispatcher.isMailDelivery(customer)
                ? deliveryDispatcher.resolveRecipient(customer) : null;
    }

    private String message(BusinessException e) {
        return SafeErrorPolicy.resolveBusinessMessage(e, messageSource, LocaleContextHolder.getLocale());
    }

    private String unexpected(Long invoiceId, RuntimeException e) {
        log.warn("請求書の一括送付に失敗: invoiceId={} exceptionClass={} detail={}",
                invoiceId, LogRedaction.exceptionType(e), LogRedaction.safeThrowableSummary(e));
        return SafeErrorPolicy.statusMessage(500, messageSource, LocaleContextHolder.getLocale());
    }

    /** 申請中・送付済みで、もう何もする必要が無い。失敗とは分けて知らせる。 */
    private static final class AlreadyHandledException extends BusinessException {
        private AlreadyHandledException(String messageKey) {
            super(409, messageKey, new Object[0]);
        }
    }
}
