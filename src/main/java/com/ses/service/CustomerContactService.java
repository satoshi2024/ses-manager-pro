package com.ses.service;

import com.ses.dto.customer.CustomerContactDto;
import com.ses.dto.customer.CustomerContactSaveRequest;
import com.ses.entity.CustomerContact;

import java.time.LocalDate;
import java.util.List;

public interface CustomerContactService {
    List<CustomerContactDto> list(Long customerId, LocalDate asOf);
    List<CustomerContactDto> recipientCandidates(Long customerId, LocalDate asOf, String role);

    default List<CustomerContactDto> recipientCandidates(Long customerId, LocalDate asOf) {
        return recipientCandidates(customerId, asOf, null);
    }
    List<CustomerContactDto> duplicateCandidates(Long customerId, String email, String phone, Long excludeId);
    CustomerContactDto create(Long customerId, CustomerContactSaveRequest request);
    CustomerContactDto update(Long customerId, Long contactId, CustomerContactSaveRequest request);
    CustomerContactDto retire(Long customerId, Long contactId, LocalDate validTo, Integer version);
    String resolveRecipientEmail(Long customerId, Long contactId, LocalDate asOf);

    /** 督促等の送信先として解決した担当者（担当者IDと実メールアドレス。表示用DTOのマスクは掛けない）。 */
    record Recipient(Long contactId, String email) {
    }

    /**
     * 基準日時点で有効な主担当（primary_flag=1）のうち、メールアドレスを持つ担当者を返す（#1217）。
     * 主担当が居ない・メール未登録の場合は null（呼出側が顧客の旧連絡先へフォールバックする）。
     */
    default Recipient resolvePrimaryRecipient(Long customerId, LocalDate asOf) {
        return null;
    }

    CustomerContact getOwnedOrThrow(Long customerId, Long contactId);

    /**
     * 顧客の新規登録と同時に、最初の主担当を登録する。登録者本人が同じ transaction で作った顧客だけに使うため、
     * 担当範囲（まだ割当が無い）は見ない。
     */
    default void createInitialPrimary(Long customerId, String name, String phone) {
        throw new UnsupportedOperationException();
    }
}
