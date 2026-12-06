package com.ses.dto.user;

import lombok.Data;

import java.util.List;

/** 利用者と権限グループの割当の1行。 */
@Data
public class PermissionAssignmentDto {
    private Long userId;
    private String username;
    private String realName;
    private String role;
    private Integer status;
    private List<Long> groupIds;
    /** 操作者本人の行か（本人の割当は変えられない）。 */
    private boolean self;
}
