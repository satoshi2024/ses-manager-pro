package com.ses.dto.invoice;

import lombok.Data;

/**
 * 実績から辿る要員名情報（#864）。
 * 既存請求書明細の engineer_display_name が「-」のとき、表示時フォールバック
 * （カナ／氏名の先頭1文字）を解決するためだけに使う。フルネームは画面・帳票へ出さない。
 */
@Data
public class WorkRecordEngineerNameDto {
    private Long workRecordId;
    private String initialName;
    private String fullNameKana;
    private String fullName;
}
