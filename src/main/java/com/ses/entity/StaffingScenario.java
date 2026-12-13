package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ses.common.base.BaseEntity;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/**
 * 需給計画シナリオ（仮配置・本データを変更しない）。
 *
 * <p>{@code base_date} 時点の実データをcopyし、scenario操作は
 * {@code t_staffing_scenario} / {@code t_staffing_scenario_allocation} のみを更新する（R3.3）。
 * 可視性: owner本人 ＋ {@code shared_flag=1} なら同一組織scope内（design §5.3）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_staffing_scenario")
public class StaffingScenario extends BaseEntity {

    /** 作成者ID（閲覧scopeの起点） */
    @NotNull(message = "作成者は必須です")
    private Long ownerUserId;

    /** scenario名 */
    @NotBlank(message = "シナリオ名は必須です")
    private String name;

    /** 実データcopy基準日（snapshot） */
    @NotNull(message = "基準日は必須です")
    private LocalDate baseDate;

    /** 共有フラグ（1=同一組織scope内で共有） */
    private Integer sharedFlag;

    /** 仮定メモのJSON */
    private String assumptionsJson;

    // ---- 部分更新の送信有無（#438）----
    // 未送信（setter未呼出）と明示nullを区別し、未送信項目は既存値を保持する。
    // DB列ではなく、API応答にも出さない内部状態。
    @TableField(exist = false)
    @JsonIgnore
    @EqualsAndHashCode.Exclude
    private boolean nameSpecified;
    @TableField(exist = false)
    @JsonIgnore
    @EqualsAndHashCode.Exclude
    private boolean baseDateSpecified;
    @TableField(exist = false)
    @JsonIgnore
    @EqualsAndHashCode.Exclude
    private boolean sharedFlagSpecified;
    @TableField(exist = false)
    @JsonIgnore
    @EqualsAndHashCode.Exclude
    private boolean assumptionsJsonSpecified;

    public void setName(String name) {
        this.name = name;
        this.nameSpecified = true;
    }

    public void setBaseDate(LocalDate baseDate) {
        this.baseDate = baseDate;
        this.baseDateSpecified = true;
    }

    public void setSharedFlag(Integer sharedFlag) {
        this.sharedFlag = sharedFlag;
        this.sharedFlagSpecified = true;
    }

    public void setAssumptionsJson(String assumptionsJson) {
        this.assumptionsJson = assumptionsJson;
        this.assumptionsJsonSpecified = true;
    }
    /** 現在ユーザーが編集・削除できるか（ownerのみtrue）。画面のボタン表示用でDB列ではない。 */
    @TableField(exist = false)
    @EqualsAndHashCode.Exclude
    private Boolean editable;
}
