package com.ses.service.invoice;

import com.ses.common.exception.BusinessException;
import com.ses.dto.InvoiceDetailDto;
import com.ses.dto.mail.MailAttachment;
import com.ses.entity.Customer;
import com.ses.entity.Invoice;
import com.ses.service.CustomerService;
import com.ses.service.InvoicePdfService;
import com.ses.service.InvoiceService;
import com.ses.service.MailService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.LegalEntityContextService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@lombok.extern.slf4j.Slf4j
@Service
@RequiredArgsConstructor
public class InvoiceDeliveryDispatcher {

    private final CustomerService customerService;
    private final InvoiceService invoiceService;
    private final LegalEntityContextService legalEntityContextService;
    private final MailService mailService;
    private final InvoicePdfService invoicePdfService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.CustomerContactMapper customerContactMapper;

    /**
     * 今の利用者の tenant・法人の請求書だけを返す（顧客も同じ tenant・法人であること）。他は 404。
     * 以前は電子インボイスの service が同じ確認をしていた（JP PINT の削除で、ここへ移した）。
     */
    public Invoice requireScopedInvoice(Long invoiceId) {
        String securityTenantId = legalEntityContextService.requireTenantId();
        String explicitTenantId = AccountingTenantContextHolder.requireTenantContext();
        if (securityTenantId == null || securityTenantId.isBlank() || !securityTenantId.equals(explicitTenantId)) {
            throw BusinessException.of(403, "TENANT_CONTEXT_MISMATCH");
        }
        Long legalEntityId = legalEntityContextService.requireCurrentLegalEntityId();
        if (legalEntityId == null) {
            throw BusinessException.of(403, "TENANT_CONTEXT_REQUIRED");
        }
        Invoice invoice = invoiceId == null ? null : invoiceService.getById(invoiceId);
        if (invoice == null || invoice.getCustomerId() == null || !legalEntityId.equals(invoice.getLegalEntityId())
                || customerService.lambdaQuery()
                        .eq(Customer::getId, invoice.getCustomerId())
                        .eq(Customer::getTenantId, securityTenantId.trim())
                        .eq(Customer::getLegalEntityId, legalEntityId)
                        .one() == null) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }
        return invoice;
    }

    /** 請求書の顧客（無ければ 404）。 */
    public Customer requireCustomer(Long customerId) {
        Customer customer = customerId == null ? null : customerService.getById(customerId);
        if (customer == null) {
            throw BusinessException.of(404, "error.invoice.customerNotFound");
        }
        return customer;
    }

    /**
     * 顧客の送付方法設定(delivery_preference)に基づき、請求書の送付をディスパッチする。
     *
     * <p>#1126: 送付は承認（invoice.send）完了後にだけ行う。承認申請の時点では
     * 請求書は「未送付」のままなので、未送付の請求書への dispatch は直接APIで
     * 呼ばれても409で拒否する（画面の呼び順だけに頼らないサーバー側ゲート）。
     * 通常経路は {@code InvoiceApprovalAdapter.applyApproved} が承認適用で
     * 「送付済」へ遷移させた直後にここを呼ぶ。送付済以降の再送は許可する。</p>
     *
     * <p>#1125: EMAIL送付は請求書PDFを添付し、本文に請求書番号・請求金額・
     * 支払期限を書く。PDF生成に失敗したらメール自体を作らない（fail closed）。</p>
     *
     * <p>承認transaction内から呼ばれた場合、宛先解決とPDF生成はそのtransaction内で
     * 行い（失敗すれば承認ごとrollback）、実送信への引き渡しだけを
     * {@code MailServiceImpl} がcommit後へ遅らせる（PR #1110 review 中1）。
     * commitが失敗すればメールは送られない。</p>
     */
    public void dispatch(Long invoiceId, Long customerId) {
        Invoice invoice = invoiceId == null ? null : invoiceService.getById(invoiceId);
        if (invoice == null) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }
        if ("未送付".equals(invoice.getStatus()) || "返還済".equals(invoice.getStatus())) {
            throw BusinessException.of(409, "error.invoice.dispatchBeforeApproval");
        }
        Customer customer = requireCustomer(customerId);

        if (isMailDelivery(customer)) {
            String recipient = resolveRecipient(customer);
            // PDF生成が先。失敗・空なら例外で止め、中身のないメールを送らない。
            InvoiceDetailDto detail = invoiceService.detail(invoiceId);
            byte[] pdf = invoicePdfService.generate(detail);
            if (pdf == null || pdf.length == 0) {
                throw BusinessException.of(500, "error.invoice.pdfGenerateFailed");
            }
            String invoiceNo = detail.getInvoiceNo() != null ? detail.getInvoiceNo()
                    : invoice.getInvoiceNo();
            String fileName = (invoiceNo == null || invoiceNo.isBlank() ? "invoice" : invoiceNo) + ".pdf";
            mailService.sendWithAttachment(recipient,
                    "請求書送付のお知らせ" + (invoiceNo == null ? "" : "（" + invoiceNo + "）"),
                    invoiceMailBody(detail),
                    invoiceId,
                    new MailAttachment(fileName, "application/pdf", pdf),
                    com.ses.entity.MailDelivery.PURPOSE_INVOICE_DELIVERY);
        } else {
            // 手動の送付（手渡し・郵送など）はメールを送らず、送った内容の控えだけを台帳へ残す（#1879）。
            // 控えを作れなくても送付の記録は止めない。次にPDFを開いた時に登録される。
            try {
                invoicePdfService.archiveSent(invoiceService.detail(invoiceId));
            } catch (RuntimeException e) {
                log.warn("送付済み請求書の控えを作れませんでした: invoiceId={} exceptionClass={} detail={}", invoiceId,
                        com.ses.common.util.LogRedaction.exceptionType(e),
                        com.ses.common.util.LogRedaction.safeThrowableSummary(e));
            }
        }
    }

    /** 顧客の送付方法がメールか。 */
    public static boolean isMailDelivery(Customer customer) {
        return "EMAIL".equalsIgnoreCase(customer.getDeliveryPreference());
    }

    /** 顧客の送付方法がメールであることを確かめる。画面からの再送の前に使う（#1266）。 */
    public void assertMailDelivery(Long customerId) {
        if (!isMailDelivery(requireCustomer(customerId))) {
            throw BusinessException.of(409, "error.invoice.resendNotEmail");
        }
    }

    /** 送付メールの本文。どの請求書か分かるよう番号・金額・支払期限を必ず入れる（#1125）。 */
    static String invoiceMailBody(InvoiceDetailDto detail) {
        StringBuilder body = new StringBuilder();
        // #1231: 本文にも発行法人名を入れ、どの会社からの請求書か分かるようにする。
        if (detail.getCompanyName() != null && !detail.getCompanyName().isBlank()) {
            body.append(detail.getCompanyName().trim()).append("\n\n");
        }
        body.append("請求書を添付いたします。ご確認をお願いいたします。\n\n");
        body.append("請求書番号: ").append(detail.getInvoiceNo() == null ? "-" : detail.getInvoiceNo()).append("\n");
        java.math.BigDecimal total = detail.getEffectiveTotal() != null
                ? detail.getEffectiveTotal() : detail.getTotal();
        body.append("RETURN".equals(detail.getInvoiceType()) ? "返還金額: " : "請求金額: ");
        if (total == null) {
            body.append("-");
        } else {
            body.append("¥").append(java.text.NumberFormat
                    .getIntegerInstance(java.util.Locale.JAPAN).format(total));
        }
        body.append("\n");
        body.append("支払期限: ")
                .append(detail.getDueDate() == null ? "-" : detail.getDueDate().toString())
                .append("\n");
        return body.toString();
    }

    /**
     * EMAIL送付の宛先（#668）。顧客画面の担当者メールはCRM主担当
     * （{@code t_customer_contact}）を旧列 {@code m_customer.contact_email} へ重ねて表示し、
     * 新規書込みでは旧列をNULLにしているため、旧列だけを読むと画面にメールがある顧客でも
     * 宛先NULLになり {@code t_mail_delivery.recipient} のNOT NULL制約で500になっていた。
     * 表示と同じく有効な主担当のメールを正とし、無い場合だけ旧列へフォールバックする
     * （主担当が無いときに先頭の担当者へ暗黙fallbackしない規則も表示側と揃える）。
     * どちらも無ければ500ではなく400の業務エラーで返す。
     */
    public String resolveRecipient(Customer customer) {
        String recipient = null;
        if (customerContactMapper != null && customer.getId() != null) {
            String tenantId = AccountingTenantContextHolder.requireTenantContext();
            for (com.ses.entity.CustomerContact contact : customerContactMapper
                    .selectActiveForCustomersForTenant(java.util.List.of(customer.getId()), tenantId,
                            java.time.LocalDate.now())) {
                if (contact.getPrimaryFlag() != null && contact.getPrimaryFlag() == 1
                        && contact.getEmail() != null && !contact.getEmail().isBlank()) {
                    recipient = contact.getEmail().trim();
                    break;
                }
            }
        }
        if (recipient == null && customer.getContactEmail() != null
                && !customer.getContactEmail().isBlank()) {
            recipient = customer.getContactEmail().trim();
        }
        if (recipient == null || !recipient.contains("@")) {
            throw BusinessException.of(400, "error.invoice.recipientEmailRequired");
        }
        return recipient;
    }
}
