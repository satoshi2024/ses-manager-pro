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
}
