package com.ses.service;

import com.ses.dto.organization.LegalEntityAssignmentPreview;
import com.ses.dto.organization.LegalEntityAssignmentRequest;

import java.util.List;

/** 組織・原価部門の法人の番号を、全ての組織へ同じ値で割り当てる（管理者だけ）。 */
public interface OrganizationLegalEntityService {

    /** 法人の番号の上限（9桁。画面の数値の入力と外部連携の数値の範囲に収める）。 */
    long MAX_LEGAL_ENTITY_ID = 999_999_999L;

    /** 既に使われている番号（入力欄の候補）。 */
    List<Long> usedLegalEntityIds();

    /** 実行の前の件数。書き込まない。 */
    LegalEntityAssignmentPreview preview(Long legalEntityId);

    /**
     * 全ての（論理削除されていない）組織と原価部門に同じ番号を割り当てる。1つの transaction で、組織の行をID昇順に排他 lock して
     * から数え直し、監査を同じ transaction に必ず書く。
     */
    LegalEntityAssignmentPreview assign(LegalEntityAssignmentRequest request);
}
