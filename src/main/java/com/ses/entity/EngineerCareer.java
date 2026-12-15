package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.time.LocalDate;

@Data
@TableName("t_engineer_career")
public class EngineerCareer {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long engineerId;
    private LocalDate periodFrom;
    private LocalDate periodTo;
    /** 案件名（t_engineer_career.project_name VARCHAR(200)。超過は500ではなく入力エラーにする #510） */
    @Size(max = 200, message = "error.engineerCareer.validation.projectNameTooLong")
    private String projectName;
    @Size(max = 100, message = "error.engineerCareer.validation.clientIndustryTooLong")
    private String clientIndustry;
    @Size(max = 100, message = "error.engineerCareer.validation.roleTooLong")
    private String role;
    private String description;
    @Size(max = 500, message = "error.engineerCareer.validation.techStackTooLong")
    private String techStack;
    /** チーム規模（1人以上。負の値・0は入力エラーにする #511） */
    @Min(value = 1, message = "error.engineerCareer.validation.teamSizeMin")
    private Integer teamSize;
}
