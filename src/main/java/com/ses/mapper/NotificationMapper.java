package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.dto.notification.NotificationDto;
import com.ses.entity.Notification;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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
 * ファイル再検査等）も同じく、宛先本人にだけは menu の有無で隠さない。発行側は宛先の role に合わせて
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

    @Select("<script>SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} "
            + "WHERE ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS "
            + "(SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) "
            + "AND (n.recipient_user_id IS NULL OR n.recipient_user_id = #{userId})) "
            + "AND (#{fullAccess} = true OR n.recipient_user_id IS NOT NULL OR (n.type = 'SYSTEM' AND n.organization_id IS NULL) OR <choose><when test=\"organizationIds != null and organizationIds.size() > 0\">n.organization_id IN <foreach collection='organizationIds' item='id' open='(' separator=',' close=')'>#{id}</foreach></when><otherwise>1=0</otherwise></choose>) "
            + "AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id=n.id AND r.user_id=#{userId})</script>")
    long countUnreadScoped(@Param("userId") Long userId, @Param("fullAccess") boolean fullAccess,
                           @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} LEFT JOIN t_notification_read r ON r.notification_id=n.id AND r.user_id=#{userId} "
            + "WHERE ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) AND (n.recipient_user_id IS NULL OR n.recipient_user_id = #{userId})) "
            + "AND (#{fullAccess} = true OR n.recipient_user_id IS NOT NULL OR (n.type = 'SYSTEM' AND n.organization_id IS NULL) OR <choose><when test=\"organizationIds != null and organizationIds.size() > 0\">n.organization_id IN <foreach collection='organizationIds' item='id' open='(' separator=',' close=')'>#{id}</foreach></when><otherwise>1=0</otherwise></choose>) "
            + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL </if></script>")
    long countPageForUserScoped(@Param("userId") Long userId, @Param("type") String type,
                                @Param("unreadOnly") Boolean unreadOnly, @Param("fullAccess") boolean fullAccess,
                                @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT n.*, (r.id IS NOT NULL) AS is_read FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} LEFT JOIN t_notification_read r ON r.notification_id=n.id AND r.user_id=#{userId} "
            + "WHERE ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) AND (n.recipient_user_id IS NULL OR n.recipient_user_id = #{userId})) "
            + "AND (#{fullAccess} = true OR n.recipient_user_id IS NOT NULL OR (n.type = 'SYSTEM' AND n.organization_id IS NULL) OR <choose><when test=\"organizationIds != null and organizationIds.size() > 0\">n.organization_id IN <foreach collection='organizationIds' item='id' open='(' separator=',' close=')'>#{id}</foreach></when><otherwise>1=0</otherwise></choose>) "
            + TYPE_FILTER + "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL </if>"
            + " ORDER BY is_read ASC, n.created_at DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<NotificationDto> selectPageForUserScoped(@Param("userId") Long userId, @Param("type") String type,
                                                   @Param("unreadOnly") Boolean unreadOnly, @Param("limit") int limit,
                                                   @Param("offset") int offset, @Param("fullAccess") boolean fullAccess,
                                                   @Param("organizationIds") List<Long> organizationIds);

    @Insert("<script>INSERT INTO t_notification_read (notification_id, user_id, read_at) SELECT n.id, #{userId}, CURRENT_TIMESTAMP FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} WHERE ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) AND (n.recipient_user_id IS NULL OR n.recipient_user_id = #{userId})) AND (#{fullAccess} = true OR n.recipient_user_id IS NOT NULL OR (n.type = 'SYSTEM' AND n.organization_id IS NULL) OR <choose><when test=\"organizationIds != null and organizationIds.size() > 0\">n.organization_id IN <foreach collection='organizationIds' item='id' open='(' separator=',' close=')'>#{id}</foreach></when><otherwise>1=0</otherwise></choose>) AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id=n.id AND r.user_id=#{userId})</script>")
    int markAllReadForUserScoped(@Param("userId") Long userId, @Param("fullAccess") boolean fullAccess,
                                 @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} WHERE n.id=#{notificationId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) AND (n.recipient_user_id IS NULL OR n.recipient_user_id = #{userId})) AND (#{fullAccess} = true OR n.recipient_user_id IS NOT NULL OR (n.type = 'SYSTEM' AND n.organization_id IS NULL) OR <choose><when test=\"organizationIds != null and organizationIds.size() > 0\">n.organization_id IN <foreach collection='organizationIds' item='id' open='(' separator=',' close=')'>#{id}</foreach></when><otherwise>1=0</otherwise></choose>)</script>")
    long countVisibleScoped(@Param("notificationId") Long notificationId, @Param("userId") Long userId,
                            @Param("fullAccess") boolean fullAccess, @Param("organizationIds") List<Long> organizationIds);
    @Select("SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} WHERE " +
            "((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) AND (n.recipient_user_id IS NULL OR n.recipient_user_id = #{userId})) " +
            "AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id=n.id AND r.user_id=#{userId})")
    long countUnread(@Param("userId") Long userId);

    /**
     * 対象ユーザーの未読通知を一括で既読化する（1回のINSERT..SELECTで完結）。
     * ループでの1件ずつのINSERTより高速で、旧実装が持っていた1000件上限も無い。
     */
    @Insert("INSERT INTO t_notification_read (notification_id, user_id, read_at) " +
            "SELECT n.id, #{userId}, CURRENT_TIMESTAMP FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} WHERE " +
            "((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) AND (n.recipient_user_id IS NULL OR n.recipient_user_id = #{userId})) AND " +
            "NOT EXISTS (SELECT 1 FROM t_notification_read r " +
            "WHERE r.notification_id = n.id AND r.user_id = #{userId})")
    int markAllReadForUser(@Param("userId") Long userId);

    @Select("<script>" +
            "SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} " +
            "LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} " +
            "<where> ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) AND (n.recipient_user_id IS NULL OR n.recipient_user_id = #{userId})) " +
            TYPE_FILTER + " " +
            "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL </if> " +
            "</where> " +
            "</script>")
    long countPageForUser(@Param("userId") Long userId, @Param("type") String type, @Param("unreadOnly") Boolean unreadOnly);

    @Select("<script>" +
            "SELECT n.*, (r.id IS NOT NULL) AS is_read FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} " +
            "LEFT JOIN t_notification_read r ON r.notification_id = n.id AND r.user_id = #{userId} " +
            "<where> ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) AND (n.recipient_user_id IS NULL OR n.recipient_user_id = #{userId})) " +
            TYPE_FILTER + " " +
            "<if test='unreadOnly != null and unreadOnly == true'> AND r.id IS NULL </if> " +
            "</where> " +
            "ORDER BY is_read ASC, n.created_at DESC LIMIT #{limit} OFFSET #{offset}" +
            "</script>")
    List<NotificationDto> selectPageForUser(@Param("userId") Long userId, @Param("type") String type, @Param("unreadOnly") Boolean unreadOnly, @Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} WHERE n.id=#{notificationId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) AND (n.recipient_user_id IS NULL OR n.recipient_user_id = #{userId}))")
    long countVisible(@Param("notificationId") Long notificationId, @Param("userId") Long userId);

    /** 明示tenant context下の通知参照。旧メソッドは単一tenant互換用に残す。 */
    @Select("SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} "
            + "WHERE n.tenant_id=#{tenantId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS "
            + "(SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) "
            + "AND (n.recipient_user_id IS NULL OR n.recipient_user_id=#{userId})) "
            + "AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id=n.id AND r.user_id=#{userId})")
    long countUnreadByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId);

    @Select("<script>SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} "
            + "WHERE n.tenant_id=#{tenantId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS "
            + "(SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) "
            + "AND (n.recipient_user_id IS NULL OR n.recipient_user_id=#{userId})) "
            + "AND (#{fullAccess}=true OR n.recipient_user_id IS NOT NULL OR (n.type='SYSTEM' AND n.organization_id IS NULL) OR "
            + "<choose><when test=\"organizationIds != null and organizationIds.size() > 0\">n.organization_id IN "
            + "<foreach collection='organizationIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</when><otherwise>1=0</otherwise></choose>) "
            + "AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id=n.id AND r.user_id=#{userId})</script>")
    long countUnreadScopedByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                   @Param("fullAccess") boolean fullAccess,
                                   @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} "
            + "LEFT JOIN t_notification_read r ON r.notification_id=n.id AND r.user_id=#{userId} "
            + "WHERE n.tenant_id=#{tenantId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS "
            + "(SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) "
            + "AND (n.recipient_user_id IS NULL OR n.recipient_user_id=#{userId})) "
            + "AND (#{fullAccess}=true OR n.recipient_user_id IS NOT NULL OR (n.type='SYSTEM' AND n.organization_id IS NULL) OR "
            + "<choose><when test=\"organizationIds != null and organizationIds.size() > 0\">n.organization_id IN "
            + "<foreach collection='organizationIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</when><otherwise>1=0</otherwise></choose>) "
            + TYPE_FILTER + " "
            + "<if test='unreadOnly != null and unreadOnly == true'>AND r.id IS NULL</if></script>")
    long countPageForUserScopedByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                        @Param("type") String type, @Param("unreadOnly") Boolean unreadOnly,
                                        @Param("fullAccess") boolean fullAccess,
                                        @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} "
            + "WHERE n.tenant_id=#{tenantId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS "
            + "(SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) "
            + "AND (n.recipient_user_id IS NULL OR n.recipient_user_id=#{userId})) "
            + TYPE_FILTER + " "
            + "<if test='unreadOnly != null and unreadOnly == true'>AND NOT EXISTS "
            + "(SELECT 1 FROM t_notification_read r WHERE r.notification_id=n.id AND r.user_id=#{userId})</if></script>")
    long countPageForUserByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                  @Param("type") String type, @Param("unreadOnly") Boolean unreadOnly);

    @Select("<script>SELECT n.*, (r.id IS NOT NULL) AS is_read FROM t_notification n "
            + "LEFT JOIN sys_user u ON u.id=#{userId} LEFT JOIN t_notification_read r "
            + "ON r.notification_id=n.id AND r.user_id=#{userId} WHERE n.tenant_id=#{tenantId} "
            + "AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS "
            + "(SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) "
            + "AND (n.recipient_user_id IS NULL OR n.recipient_user_id=#{userId})) "
            + TYPE_FILTER + " "
            + "<if test='unreadOnly != null and unreadOnly == true'>AND r.id IS NULL</if> "
            + "ORDER BY is_read ASC, n.created_at DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<NotificationDto> selectPageForUserByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                                    @Param("type") String type, @Param("unreadOnly") Boolean unreadOnly,
                                                    @Param("limit") int limit, @Param("offset") int offset);

    @Select("<script>SELECT n.*, (r.id IS NOT NULL) AS is_read FROM t_notification n "
            + "LEFT JOIN sys_user u ON u.id=#{userId} LEFT JOIN t_notification_read r "
            + "ON r.notification_id=n.id AND r.user_id=#{userId} WHERE n.tenant_id=#{tenantId} "
            + "AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS "
            + "(SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) "
            + "AND (n.recipient_user_id IS NULL OR n.recipient_user_id=#{userId})) "
            + "AND (#{fullAccess}=true OR n.recipient_user_id IS NOT NULL OR (n.type='SYSTEM' AND n.organization_id IS NULL) OR "
            + "<choose><when test=\"organizationIds != null and organizationIds.size() > 0\">n.organization_id IN "
            + "<foreach collection='organizationIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</when><otherwise>1=0</otherwise></choose>) "
            + TYPE_FILTER + " "
            + "<if test='unreadOnly != null and unreadOnly == true'>AND r.id IS NULL</if> "
            + "ORDER BY is_read ASC, n.created_at DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<NotificationDto> selectPageForUserScopedByTenant(@Param("tenantId") String tenantId,
                                                           @Param("userId") Long userId,
                                                           @Param("type") String type,
                                                           @Param("unreadOnly") Boolean unreadOnly,
                                                           @Param("limit") int limit, @Param("offset") int offset,
                                                           @Param("fullAccess") boolean fullAccess,
                                                           @Param("organizationIds") List<Long> organizationIds);

    @Select("<script>SELECT COUNT(*) FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} "
            + "WHERE n.tenant_id=#{tenantId} AND n.id=#{notificationId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR "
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
            + "AND n.id=#{notificationId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS "
            + "(SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) "
            + "AND (n.recipient_user_id IS NULL OR n.recipient_user_id=#{userId}))")
    long countVisibleByTenant(@Param("tenantId") String tenantId, @Param("notificationId") Long notificationId,
                              @Param("userId") Long userId);

    @Insert("<script>INSERT INTO t_notification_read (notification_id, user_id, read_at) "
            + "SELECT n.id, #{userId}, CURRENT_TIMESTAMP FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} "
            + "WHERE n.tenant_id=#{tenantId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS "
            + "(SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) "
            + "AND (n.recipient_user_id IS NULL OR n.recipient_user_id=#{userId})) "
            + "AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id=n.id AND r.user_id=#{userId})</script>")
    int markAllReadForUserByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId);

    @Insert("<script>INSERT INTO t_notification_read (notification_id, user_id, read_at) "
            + "SELECT n.id, #{userId}, CURRENT_TIMESTAMP FROM t_notification n LEFT JOIN sys_user u ON u.id=#{userId} "
            + "WHERE n.tenant_id=#{tenantId} AND ((u.role IS NULL OR u.role='管理者' OR (n.recipient_user_id=u.id AND n.type IN ('ACCOUNT_SECURITY','APPROVAL_APPROVED','APPROVAL_STEP_APPROVED','APPROVAL_CONFLICT','OVERTIME_COMPLIANCE','CERTIFICATION_EXPIRY','CERTIFICATION_REINSTATEMENT','TASK_ASSIGNED','TASK_DUE_CHANGED','TASK_DUE_SOON','TASK_OVERDUE','CASE_BLOCKED','CASE_COMPLETED','DUAL_CONFIRMATION_PENDING','DUAL_CONFIRMATION_CONFIRMED','DUAL_CONFIRMATION_REJECTED','FILE_RESCAN')) OR (n.menu_key IS NOT NULL AND EXISTS "
            + "(SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id=rm.menu_id WHERE rm.role=u.role AND m.menu_key=n.menu_key))) "
            + "AND (n.recipient_user_id IS NULL OR n.recipient_user_id=#{userId})) "
            + "AND (#{fullAccess}=true OR n.recipient_user_id IS NOT NULL OR (n.type='SYSTEM' AND n.organization_id IS NULL) OR "
            + "<choose><when test=\"organizationIds != null and organizationIds.size() > 0\">n.organization_id IN "
            + "<foreach collection='organizationIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</when><otherwise>1=0</otherwise></choose>) "
            + "AND NOT EXISTS (SELECT 1 FROM t_notification_read r WHERE r.notification_id=n.id AND r.user_id=#{userId})</script>")
    int markAllReadForUserScopedByTenant(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                         @Param("fullAccess") boolean fullAccess,
                                         @Param("organizationIds") List<Long> organizationIds);
}
