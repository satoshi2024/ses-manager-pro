package com.ses.service;

import java.util.Locale;

/**
 * 作業報告書（月報）PDF生成サービス。
 */
public interface TimesheetPdfService {
    /** 勤怠実績IDから客先提出用の作業報告書PDFを生成する。 */
    byte[] generate(Long workRecordId);

    /** locale に追随して生成する（#858項目9。法定文言は日本語併記）。 */
    default byte[] generate(Long workRecordId, Locale locale) {
        return generate(workRecordId);
    }
}
