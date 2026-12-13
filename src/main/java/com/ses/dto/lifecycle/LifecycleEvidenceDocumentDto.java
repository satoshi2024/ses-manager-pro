package com.ses.dto.lifecycle;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * タスク証跡として本人が選択できる登録済み書類の表示用DTO（#502）。
 * 画面にはタイトル・文書番号だけを出し、内部IDは選択値としてのみ使う。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LifecycleEvidenceDocumentDto {

    /** 文書ID（版一覧・完了時に送る値。画面表示はしない） */
    private Long id;

    /** 文書タイトル */
    private String title;

    /** 文書番号（業務番号。未採番なら null） */
    private String documentNo;
}
