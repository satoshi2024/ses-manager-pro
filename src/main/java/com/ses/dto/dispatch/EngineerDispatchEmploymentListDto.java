package com.ses.dto.dispatch;

import com.ses.entity.EngineerDispatchEmployment;
import lombok.Data;

import java.util.List;

/**
 * 要員詳細の「派遣の雇用条件」欄の表示用DTO（#1021）。
 * 画面の出し分け（編集ボタンの表示・BPの案内）に使う値も一緒に返す。
 * 最終的な可否はserviceのrole確認とBP判定が決める。
 */
@Data
public class EngineerDispatchEmploymentListDto {

    private Long engineerId;

    /** 要員の雇用形態（正社員／契約社員／BP）。BPの案内表示に使う。 */
    private String employmentType;

    /** 編集できるか（管理者・HRだけtrue。マネージャーは参照のみ）。 */
    private boolean canEdit;

    /** 雇用条件の履歴（適用開始日の新しい順）。 */
    private List<EngineerDispatchEmployment> items;
}
