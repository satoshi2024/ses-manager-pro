package com.ses.dto.user;

import com.ses.entity.SysUser;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * ユーザー一覧行。要員↔アカウント紐付けの有無を付与する。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class SysUserListDto extends SysUser {

    /**
     * 要員マスタと紐付いているか。
     *
     * <p>ロールが {@code 要員} の行だけ設定し、それ以外は null にする。要員以外のロールに
     * 紐付けは不要であり、null と false を区別しないと全ユーザーへ不要な警告が出るため。
     *
     * <p>role=要員 かつ false は明確な不備である。紐付けが無い要員アカウントは
     * ログインしても `/my/timesheet` が常に403（error.my.notLinked）になり、何も操作できない。
     */
    private Boolean engineerLinked;

    /** ログイン中の本人の行か。本人は無効化・削除できないため、画面でボタンを無効化する（#1193）。 */
    private boolean selfAccount;

    /** 今日有効な所属組織（主所属が先）。無ければ空。 */
    private java.util.List<String> organizationNames = java.util.List.of();

    /** 所属が無いと業務の登録ができないロール（営業・HR・マネージャー）なのに、今日有効な所属が無いか（#1601）。 */
    private boolean organizationMissing;

    /** 紐付いている要員の氏名（ロールが要員の時だけ）。 */
    private String engineerName;
}
