package com.ses.service.invoice;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Customer;
import com.ses.service.CustomerService;
import com.ses.service.DigitalInvoiceService;
import com.ses.service.MailService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class InvoiceDeliveryDispatcher {

    private final CustomerService customerService;
    private final DigitalInvoiceService digitalInvoiceService;
    private final MailService mailService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.CustomerContactMapper customerContactMapper;

    /**
     * 顧客の送付方法設定(delivery_preference)に基づき、請求書の送付をディスパッチする。
     */
    public void dispatch(Long invoiceId, Long customerId, String specVersion) {
        Customer customer = customerService.getById(customerId);
        if (customer == null) {
            throw BusinessException.of(404, "error.invoice.customerNotFound");
        }

        String pref = customer.getDeliveryPreference();
        if ("PEPPOL".equalsIgnoreCase(pref)) {
            // JP PINT送信キューに登録
            digitalInvoiceService.enqueueInvoiceForSend(invoiceId, specVersion, customerId);
        } else if ("EMAIL".equalsIgnoreCase(pref)) {
            mailService.send(resolveRecipient(customer), "請求書送付のお知らせ", "請求書を添付します。", invoiceId);
        } else {
            // PDF (手動送付等)
            // 何もしない、もしくはPDF生成タスクキューに積む
        }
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
    private String resolveRecipient(Customer customer) {
        String recipient = null;
        if (customerContactMapper != null && customer.getId() != null) {
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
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
