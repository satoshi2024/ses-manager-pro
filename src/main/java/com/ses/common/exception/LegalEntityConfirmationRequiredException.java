package com.ses.common.exception;

import com.ses.dto.organization.LegalEntityConfirmation;
import lombok.Getter;

/** 組織・原価部門の保存で、法人の番号が混ざる・空のままになるため、確認が要る（409。確認に要る値を data で返す）。 */
@Getter
public class LegalEntityConfirmationRequiredException extends RuntimeException {

    private final transient LegalEntityConfirmation confirmation;

    public LegalEntityConfirmationRequiredException(LegalEntityConfirmation confirmation) {
        super("error.organization.legalEntity.confirmRequired");
        this.confirmation = confirmation;
    }
}
