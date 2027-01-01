package com.ses.dto.user;

import lombok.Data;

/** 利用者一覧に出す、利用者ごとの所属組織・紐付いた要員の名前の1行（#1601）。 */
@Data
public class UserAffiliationRow {

    private Long userId;
    private String name;
}
