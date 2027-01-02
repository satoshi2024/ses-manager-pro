package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.dto.notification.NotificationDto;
import com.ses.entity.Notification;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 通知Mapper。
 *
 * <p>{@code *Scoped} 系は組織スコープ付きの母集団を返す。組織条件は
 * <b>宛先が特定されていない全体通知({@code recipient_user_id IS NULL})にだけ</b>適用する。
 * 宛先指定通知は {@code recipient_user_id} で既に本人限定になっており、そこへ発行時点の組織を
 * 重ねると、本人が異動した瞬間に自分宛の通知が一覧から消え既読にもできなくなる。
 *
 * <p>口座の安全の通知（{@code ACCOUNT_SECURITY}）の本人宛は、menu に結ばずに本人へ出す（menu の無い role にも届く。ENT-AUTH-E B13）。
 * <p>#1225: 本人宛に作られる種類（承認結果・時間外注意・資格期限・タスク割当・ライフサイクル手続き・
 * ファイル再検査・健康担当の割当変更等）も同じく、宛先本人にだけは menu の有無で隠さない。発行側は宛先の role に合わせて
 * 本人が開ける menu・リンクで作るが、既存行（menu=approval/work-record/engineer 等）も本人には出す。
 * 他人宛・宛先なしは従来どおり menu で絞り、リンク先の認可は緩めない（要員向けリンクの読み替えは
 * {@code NotificationServiceImpl} が表示時に行う）。承認却下・差戻し（APPROVAL_REJECTED/RETURNED）は
 * 本人向けの別通知（LEAVE_REJECTED 等）があるため二重表示を避けて対象外。
 */
@Mapper
public interface NotificationMapper extends BaseMapper<Notification> {

    /**
     * 通知種別の絞り込み。{@code category:<分類>} は {@link com.ses.service.notification.NotificationTypeCategory}
     * の LIKE パターンへ展開し（#540）、それ以外の値は従来どおり完全一致で絞り込む。
     */
    String TYPE_FILTER = "<if test='type != null and type != \"\"'> AND "
            + "<choose><when test='@com.ses.service.notification.NotificationTypeCategory@isCategory(type)'>"
            + "<foreach collection='@com.ses.service.notification.NotificationTypeCategory@likePatterns(type)' "
            + "item='typePattern' open='(' separator=' OR ' close=')'>n.type LIKE #{typePattern}</foreach>"
            + "</when><otherwise>n.type = #{type}</otherwise></choose> </if>";

    /**
     * #1248: 可視条件を「本人宛」と「全員宛（recipient_user_id IS NULL）」の2枝へ分解する。
     *
     * <p>従来は {@code (管理者 OR 本人宛の個人種別 OR menu可) AND (宛先なし OR 本人宛)} という
     * OR の形で、宛先の索引が使えず t_notification 全件を読んでいた。分解後の意味は従来と同一
     * （本人宛枝では組織条件は宛先ありのため常に真、全員宛枝では個人種別の特例は効かない）。
     * 各枝は {@code (tenant_id, recipient_user_id, ...)} 索引（V264）で引ける。
     * menu 可否も行ごとの EXISTS ではなく menu_key の IN 集合で判定する（意味は同一）。
     */
    String PERSONAL_TYPES = "'ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED',"
            + "'APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY',"
            + "'CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON',"
            + "'TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING',"
            + "'DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN','HEALTH_GROUP_CHANGED',"
            // 本人宛の健康・面談・1on1（#1283 review 中1）。menu（health-worker / interview /
            // oneOnOneManagement）を持たない要員ロール本人にも一覧・未読数・既読で出す。
            // リンクは発行側が受信者ごとに本人が開ける画面へ寄せる（既存行は表示時に読み替える）。
            + "'HEALTH_NOTICE','INTERVIEW_CONFIRMED','INTERVIEW_CHANGED','INTERVIEW_CANCELLED',"
            + "'INTERVIEW_REMINDER','ONE_ON_ONE_REQUESTED','ONE_ON_ONE_SCHEDULED','ONE_ON_ONE_CANCELLED',"
            // #1492: 派遣の抵触日・コンプライアンス期限の個人通知は、compliance menuを持たない
            // 担当営業・HRにも本人宛として出す（遷移先の契約詳細はcontract menu・dataScopeで認可される）。
            + "'COMPLIANCE_DEADLINE'";

    String MENU_VISIBLE = "(n.menu_key IS NOT NULL AND n.menu_key IN "
            + "(SELECT m.menu_key FROM t_role_menu rm JOIN m_menu m ON m.id = rm.menu_id "
            + "WHERE rm.role = u.role))";

    /** 本人宛枝の可視条件（管理者・roleなし／個人種別／menu可）。 */
    String SELF_VISIBLE = "((u.role IS NULL OR u.role = '管理者') OR n.type IN (" + PERSONAL_TYPES
            + ") OR " + MENU_VISIBLE + ")";

    /** 全員宛枝の可視条件（管理者・roleなし／menu可。個人種別の特例は本人宛だけ）。 */
    String BROADCAST_VISIBLE = "((u.role IS NULL OR u.role = '管理者') OR " + MENU_VISIBLE + ")";

    /** 全員宛枝の組織条件（本人宛は宛先ありのため組織条件を常に満たす）。 */
    String ORG_SCOPE_BROADCAST = " AND (#{fullAccess} = true OR (n.type = 'SYSTEM' "
            + "AND n.organization_id IS NULL) OR "
            + "<choose><when test=\"organizationIds != null and organizationIds.size() > 0\">"
            + "n.organization_id IN <foreach collection='organizationIds' item='id' open='(' "
            + "separator=',' close=')'>#{id}</foreach></when><otherwise>1 = 0</otherwise></choose>)";

    @Select("<script>SELECT COALESCE(SUM(c), 0) FROM (" + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})"
            + " UNION ALL " + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + ORG_SCOPE_BROADCAST + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})"
            + ") visible_counts</script>")
    long countUnreadScoped(@Param("userId") Long userId, @Param("fullAccess") boolean fullAccess,
                           @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT COALESCE(SUM(c), 0) FROM (" + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + " UNION ALL " + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + ORG_SCOPE_BROADCAST + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + ") visible_counts</script>")
    long countPageForUserScoped(@Param("userId") Long userId, @Param("type") String type,
                                @Param("unreadOnly") Boolean unreadOnly, @Param("fullAccess") boolean fullAccess,
                                @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT * FROM (" + "SELECT n.*, (r.id IS NOT NULL) AS is_read FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + " UNION ALL " + "SELECT n.*, (r.id IS NOT NULL) AS is_read FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + ORG_SCOPE_BROADCAST + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + ") visible ORDER BY is_read ASC, created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<NotificationDto> selectPageForUserScoped(@Param("userId") Long userId, @Param("type") String type,
                                                   @Param("unreadOnly") Boolean unreadOnly, @Param("limit") int limit,
                                                   @Param("offset") int offset, @Param("fullAccess") boolean fullAccess,
                                                   @Param("organizationIds") List<Long> organizationIds);

    // 一括既読のINSERT..SELECT..UNION ALLでは、SELECTリストの裸の#{userId}はH2で型不明になるため
    // CASTで型を付ける（MySQLのCASTはBIGINTを受け付けないため、両DB共通のDECIMAL(19,0)を使う）。
    @Insert("<script>INSERT INTO t_notification_read (notification_id, user_id, read_at) " + "SELECT n.id, CAST(#{userId} AS DECIMAL(19,0)), CURRENT_TIMESTAMP FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})"
            + " UNION ALL " + "SELECT n.id, CAST(#{userId} AS DECIMAL(19,0)), CURRENT_TIMESTAMP FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + ORG_SCOPE_BROADCAST + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})" + "</script>")
    int markAllReadForUserScoped(@Param("userId") Long userId, @Param("fullAccess") boolean fullAccess,
                                 @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} WHERE n.id=#{notificationId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN (" + PERSONAL_TYPES + ")) OR (n.menu_key IS NOT NULL AND EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) AND (n.recipient_user_id IS NULL OR n.recipient_user_id = #{userId})) AND (#{fullAccess} = true OR n.recipient_user_id IS NOT NULL OR (n.type = 'SYSTEM' AND n.organization_id IS NULL) OR <choose><when test=\"organizationIds != null and organizationIds.size() > 0\">n.organization_id IN <foreach collection='organizationIds' item='id' open='(' separator=',' close=')'>#{id}</foreach></when><otherwise>1=0</otherwise></choose>)</script>")
    long countVisibleScoped(@Param("notificationId") Long notificationId, @Param("userId") Long userId,
                            @Param("fullAccess") boolean fullAccess, @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT COALESCE(SUM(c), 0) FROM (" + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})"
            + " UNION ALL " + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})"
            + ") visible_counts</script>")
    long countUnread(@Param("userId") Long userId);

    @Insert("<script>INSERT INTO t_notification_read (notification_id, user_id, read_at) " + "SELECT n.id, CAST(#{userId} AS DECIMAL(19,0)), CURRENT_TIMESTAMP FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})"
            + " UNION ALL " + "SELECT n.id, CAST(#{userId} AS DECIMAL(19,0)), CURRENT_TIMESTAMP FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})" + "</script>")
    int markAllReadForUser(@Param("userId") Long userId);

    @Select("<script>SELECT COALESCE(SUM(c), 0) FROM (" + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + " UNION ALL " + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + ") visible_counts</script>")
    long countPageForUser(@Param("userId") Long userId, @Param("type") String type, @Param("unreadOnly") Boolean unreadOnly);

    @Select("<script>SELECT * FROM (" + "SELECT n.*, (r.id IS NOT NULL) AS is_read FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + " UNION ALL " + "SELECT n.*, (r.id IS NOT NULL) AS is_read FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + ") visible ORDER BY is_read ASC, created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<NotificationDto> selectPageForUser(@Param("userId") Long userId, @Param("type") String type, @Param("unreadOnly") Boolean unreadOnly, @Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} WHERE n.id=#{notificationId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN (" + PERSONAL_TYPES + ")) OR (n.menu_key IS NOT NULL AND EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) AND (n.recipient_user_id IS NULL OR n.recipient_user_id = #{userId}))")
    long countVisible(@Param("notificationId") Long notificationId, @Param("userId") Long userId);

    @Select("<script>SELECT COALESCE(SUM(c), 0) FROM (" + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})"
            + " UNION ALL " + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})"
            + ") visible_counts</script>")
    long countUnreadByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId);

    @Select("<script>SELECT COALESCE(SUM(c), 0) FROM (" + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})"
            + " UNION ALL " + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + ORG_SCOPE_BROADCAST + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})"
            + ") visible_counts</script>")
    long countUnreadScopedByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                   @Param("fullAccess") boolean fullAccess, @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT COALESCE(SUM(c), 0) FROM (" + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + " UNION ALL " + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + ORG_SCOPE_BROADCAST + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + ") visible_counts</script>")
    long countPageForUserScopedByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                        @Param("type") String type, @Param("unreadOnly") Boolean unreadOnly,
                                        @Param("fullAccess") boolean fullAccess,
                                        @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT COALESCE(SUM(c), 0) FROM (" + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + " UNION ALL " + "SELECT COUNT(*) AS c FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + ") visible_counts</script>")
    long countPageForUserByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                  @Param("type") String type, @Param("unreadOnly") Boolean unreadOnly);

    @Select("<script>SELECT * FROM (" + "SELECT n.*, (r.id IS NOT NULL) AS is_read FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + " UNION ALL " + "SELECT n.*, (r.id IS NOT NULL) AS is_read FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + ") visible ORDER BY is_read ASC, created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<NotificationDto> selectPageForUserByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                                    @Param("type") String type, @Param("unreadOnly") Boolean unreadOnly, @Param("limit") int limit,
                                                    @Param("offset") int offset);

    @Select("<script>SELECT * FROM (" + "SELECT n.*, (r.id IS NOT NULL) AS is_read FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + " UNION ALL " + "SELECT n.*, (r.id IS NOT NULL) AS is_read FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + ORG_SCOPE_BROADCAST + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL</if>"
            + ") visible ORDER BY is_read ASC, created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<NotificationDto> selectPageForUserScopedByTenant(@Param("tenantId") String tenantId,
                                                           @Param("userId") Long userId,
                                                           @Param("type") String type,
                                                           @Param("unreadOnly") Boolean unreadOnly,
                                                           @Param("limit") int limit, @Param("offset") int offset,
                                                           @Param("fullAccess") boolean fullAccess,
                                                           @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} "
            + "WHERE n.tenant_id=#{tenantId} AND n.id=#{notificationId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN (" + PERSONAL_TYPES + ")) OR "
            + "(n.menu_key IS NOT NULL AND EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id "
            + "WHERE rm.role=u.role AND m.menu_key=n.menu_key))) AND (n.recipient_user_id IS NULL OR n.recipient_user_id=#{userId})) "
            + "AND (#{fullAccess}=true OR n.recipient_user_id IS NOT NULL OR (n.type='SYSTEM' AND n.organization_id IS NULL) OR "
            + "<choose><when test=\"organizationIds != null and organizationIds.size() > 0\">n.organization_id IN "
            + "<foreach collection='organizationIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</when><otherwise>1=0</otherwise></choose>)</script>")
    long countVisibleScopedByTenant(@Param("tenantId") String tenantId, @Param("notificationId") Long notificationId,
                                    @Param("userId") Long userId, @Param("fullAccess") boolean fullAccess,
                                    @Param("organizationIds") List<Long> organizationIds);

    @Select("SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} WHERE n.tenant_id=#{tenantId} "
            + "AND n.id=#{notificationId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN (" + PERSONAL_TYPES + ")) OR (n.menu_key IS NOT NULL AND EXISTS "
            + "(SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) "
            + "AND (n.recipient_user_id IS NULL OR n.recipient_user_id=#{userId}))")
    long countVisibleByTenant(@Param("tenantId") String tenantId, @Param("notificationId") Long notificationId,
                              @Param("userId") Long userId);

    /**
     * 一覧に出る通知を 1 件だけ引く。見えない通知（他人宛・menu の権限なし・組織の範囲外・他 tenant）は null。
     * 条件は一覧（{@code selectPageForUserScopedByTenant}）と同じ定数を使い、番号の直接指定で一覧より広く読めないようにする。
     */
    @Select("<script>SELECT n.* FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} "
            + "WHERE n.tenant_id = #{tenantId} AND n.id = #{notificationId} AND ("
            + "(n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + ") OR "
            + "(n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + ORG_SCOPE_BROADCAST + "))</script>")
    Notification selectVisibleScopedByTenant(@Param("tenantId") String tenantId,
                                             @Param("notificationId") Long notificationId,
                                             @Param("userId") Long userId, @Param("fullAccess") boolean fullAccess,
                                             @Param("organizationIds") List<Long> organizationIds);

    @Insert("<script>INSERT INTO t_notification_read (notification_id, user_id, read_at) " + "SELECT n.id, CAST(#{userId} AS DECIMAL(19,0)), CURRENT_TIMESTAMP FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})"
            + " UNION ALL " + "SELECT n.id, CAST(#{userId} AS DECIMAL(19,0)), CURRENT_TIMESTAMP FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})" + "</script>")
    int markAllReadForUserByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId);

    @Insert("<script>INSERT INTO t_notification_read (notification_id, user_id, read_at) " + "SELECT n.id, CAST(#{userId} AS DECIMAL(19,0)), CURRENT_TIMESTAMP FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id = #{userId} AND " + SELF_VISIBLE + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})"
            + " UNION ALL " + "SELECT n.id, CAST(#{userId} AS DECIMAL(19,0)), CURRENT_TIMESTAMP FROM t_notification n LEFT JOIN sys_user u ON u.id = #{userId} WHERE n.tenant_id = #{tenantId} AND n.recipient_user_id IS NULL AND " + BROADCAST_VISIBLE + ORG_SCOPE_BROADCAST + " AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id AND r.user_id = #{userId})" + "</script>")
    int markAllReadForUserScopedByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                         @Param("fullAccess") boolean fullAccess,
                                         @Param("organizationIds") List<Long> organizationIds);

    /**
     * 保持期間を過ぎた「既読」のお知らせを消す（#1248。1回 {@code limit} 件まで）。
     *
     * <p>fail-safe: 本人宛は宛先本人が既読にした行だけ、全員宛は「見えるはずの有効な利用者
     * （管理者、または対象 menu を持つ role）全員が既読」の行だけを消す。未読が1人でも残る
     * 全員宛・誰も読んでいない行は消さない。口座の安全（ACCOUNT_SECURITY）は重要として
     * 期間を過ぎても消さない。既読行（t_notification_read）は FK の ON DELETE CASCADE で消える。</p>
     */
    @Delete("DELETE FROM t_notification WHERE id IN (SELECT id FROM (SELECT n.id "
            + "FROM t_notification n WHERE n.created_at < #{cutoff} "
            + "AND n.type <> 'ACCOUNT_SECURITY' AND ("
            + "(n.recipient_user_id IS NOT NULL AND EXISTS (SELECT 1 FROM t_notification_read r "
            + "WHERE r.notification_id = n.id AND r.user_id = n.recipient_user_id)) "
            + "OR (n.recipient_user_id IS NULL "
            + "AND EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id = n.id) "
            + "AND NOT EXISTS (SELECT 1 FROM sys_user u WHERE u.tenant_id = n.tenant_id "
            + "AND u.status = 1 AND COALESCE(u.deleted_flag, 0) = 0 "
            + "AND (u.role = '管理者' OR (n.menu_key IS NOT NULL AND EXISTS "
            + "(SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id = rm.menu_id "
            + "WHERE rm.role = u.role AND m.menu_key = n.menu_key))) "
            + "AND NOT EXISTS (SELECT 1 FROM t_notification_read r2 "
            + "WHERE r2.notification_id = n.id AND r2.user_id = u.id)))) "
            + "ORDER BY n.created_at LIMIT #{limit}) old)")
    int purgeReadOlderThan(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);
}
