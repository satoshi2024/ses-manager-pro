package com.ses.dto.organization;

import java.util.List;

/**
 * 組織・原価部門の保存に、法人の番号の確認が要る時の応答（409 の data）。
 *
 * @param confirmationRequired  確認が要る（常に true。他の 409 と見分ける印）
 * @param legalEntityId         保存しようとした番号（番号なしは null）
 * @param currentLegalEntityIds 今の組織に付いている番号
 */
public record LegalEntityConfirmation(boolean confirmationRequired, Long legalEntityId,
                                      List<Long> currentLegalEntityIds) {
}
