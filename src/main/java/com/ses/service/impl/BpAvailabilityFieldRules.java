package com.ses.service.impl;

import com.ses.common.exception.BusinessException;

/**
 * 外部要員在庫（t_bp_availability）の入力規則。在庫編集（PUT /api/bp-availabilities/{id}）と
 * 要員空き取込の確定で同じ規則・同じメッセージキーを使う。
 * 列長を超えた値をそのまま保存すると DB 例外で 500 になるため、項目別の入力エラー（400）にする（#558）。
 * 単価・経験年数の負数も同じく入力エラーにする（#559）。
 */
public final class BpAvailabilityFieldRules {

    /** t_bp_availability.initial_name VARCHAR(50)（V45）。画面の maxlength と揃える。 */
    public static final int INITIAL_NAME_MAX_LENGTH = 50;
    /** t_bp_availability.remarks VARCHAR(500)（V45）。 */
    public static final int REMARKS_MAX_LENGTH = 500;
    /** t_bp_availability_ingestion.review_note VARCHAR(500)（V45）。 */
    public static final int REVIEW_NOTE_MAX_LENGTH = 500;
    /** スキル/経歴の入力上限。LONGTEXT列だが過大入力で一覧が崩れるため画面・API共通で制限する（#590）。 */
    public static final int SKILLS_MAX_LENGTH = 2000;
    /** 単価（円）の上限。見積・案件の単価と同じ10桁以内に収める（#590）。 */
    public static final long UNIT_PRICE_MAX = 9_999_999_999L;

    private BpAvailabilityFieldRules() {
    }

    public static void assertInitialName(String initialName) {
        assertMaxLength(initialName, INITIAL_NAME_MAX_LENGTH, "error.bpAvailability.validation.initialNameTooLong");
    }

    public static void assertRemarks(String remarks) {
        assertMaxLength(remarks, REMARKS_MAX_LENGTH, "error.bpAvailability.validation.remarksTooLong");
    }

    public static void assertReviewNote(String reviewNote) {
        assertMaxLength(reviewNote, REVIEW_NOTE_MAX_LENGTH, "error.bpAvailability.validation.reviewNoteTooLong");
    }

    public static void assertSkills(String skillsJson) {
        assertMaxLength(skillsJson, SKILLS_MAX_LENGTH, "error.bpAvailability.validation.skillsTooLong");
    }

    /** 単価（円）は 0 以上・上限以下（#559/#590）。 */
    public static void assertUnitPrice(Long unitPrice) {
        if (unitPrice != null && unitPrice < 0) {
            throw BusinessException.of(400, "error.bpAvailability.validation.unitPriceNegative");
        }
        if (unitPrice != null && unitPrice > UNIT_PRICE_MAX) {
            throw BusinessException.of(400, "error.bpAvailability.validation.unitPriceTooLarge");
        }
    }

    /** 経験年数は 0〜100（#559/#794。要員・ポータル側の上限と揃える）。 */
    public static void assertExperienceYears(Integer experienceYears) {
        if (experienceYears != null && experienceYears < 0) {
            throw BusinessException.of(400, "error.bpAvailability.validation.experienceYearsNegative");
        }
        if (experienceYears != null && experienceYears > 100) {
            throw BusinessException.of(400, "error.bpAvailability.validation.experienceYearsTooLarge");
        }
    }

    private static void assertMaxLength(String value, int max, String messageKey) {
        if (value != null && value.length() > max) {
            throw BusinessException.of(400, messageKey);
        }
    }
}
