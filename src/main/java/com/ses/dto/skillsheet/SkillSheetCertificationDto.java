package com.ses.dto.skillsheet;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

/** 保有資格1件（有効なものだけ。取得年月つきで出す。#830） */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SkillSheetCertificationDto {
    private String name;
    private LocalDate acquiredOn;
}
