package com.ses.dto.project;

import com.ses.entity.Project;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

@Data
@EqualsAndHashCode(callSuper = true)
public class ProjectListDto extends Project {
    private String customerName;
    private List<ProjectSkillDetailDto> skills;
    /** 現在の利用者が編集・削除してよい案件か（#1505）。 */
    private boolean operable;
    /** 現在の利用者が顧客の詳細を見てよいか（#1505）。偽なら顧客名をリンクにしない。 */
    private boolean customerViewable;
}
