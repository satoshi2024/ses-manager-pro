package com.ses.dto.skillsheet;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SkillSheetOptions {
    @Builder.Default
    private boolean anonymize = false;
    @Builder.Default
    private String template = "STANDARD";
    /** 年齢を出すか（既定は出さない。#830） */
    @Builder.Default
    private boolean includeAge = false;
    /** 性別を出すか（既定は出さない。#830） */
    @Builder.Default
    private boolean includeGender = false;
    /** 最寄駅を出すか（既定は出さない。匿名化時は選択しても出さない。#830） */
    @Builder.Default
    private boolean includeNearestStation = false;

    public SkillSheetOptions(boolean anonymize, String template) {
        this.anonymize = anonymize;
        this.template = template;
    }
}
