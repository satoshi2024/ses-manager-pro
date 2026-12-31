package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.entity.BpAvailabilityIngestion;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 要員空き状況メール取込マッパー
 */
@Mapper
public interface BpAvailabilityIngestionMapper extends BaseMapper<BpAvailabilityIngestion> {

    @Select("""
        <script>
        SELECT b.*
          FROM t_bp_availability_ingestion b
          LEFT JOIN sys_user u ON u.id = b.created_by AND u.deleted_flag = 0
         WHERE b.deleted_flag = 0
           AND b.created_by IS NOT NULL
           AND u.tenant_id = #{tenantId}
           <if test="status != null and status != ''">AND b.status = #{status}</if>
         ORDER BY b.created_at DESC, b.id DESC
        </script>
        """)
    Page<BpAvailabilityIngestion> selectPageForTenant(Page<BpAvailabilityIngestion> page,
                                                       @Param("tenantId") String tenantId,
                                                       @Param("status") String status);

    @Select("""
        SELECT b.*
          FROM t_bp_availability_ingestion b
          INNER JOIN sys_user u ON u.id = b.created_by AND u.deleted_flag = 0
         WHERE b.id = #{id} AND b.deleted_flag = 0 AND u.tenant_id = #{tenantId}
        """)
    BpAvailabilityIngestion selectByIdForTenant(@Param("id") Long id,
                                                @Param("tenantId") String tenantId);

    /**
     * 同一内容の既存ジョブ（#1447）。tenant（作成者経由）・法人とも一致する行だけを返し、
     * 他tenant・他法人のジョブIDを漏らさない。却下済みは再取込を許すため除く。
     * 確定済・失敗も含める（確定済の再取込は二重在庫、失敗行は再解析・手入力で救えるため）。
     */
    @Select("""
        SELECT b.* FROM t_bp_availability_ingestion b
          INNER JOIN sys_user u ON u.id = b.created_by AND u.deleted_flag = 0
         WHERE b.deleted_flag = 0 AND b.status <> '却下'
           AND b.content_hash = #{contentHash}
           AND b.legal_entity_id = #{legalEntityId}
           AND u.tenant_id = #{tenantId}
         ORDER BY b.id ASC LIMIT 1
        """)
    BpAvailabilityIngestion selectDuplicateForTenant(@Param("tenantId") String tenantId,
                                                     @Param("legalEntityId") Long legalEntityId,
                                                     @Param("contentHash") String contentHash);

    /** 解析workerの状態遷移も、作成者ユーザーのtenant ownershipを条件にする。 */
    @Update("UPDATE t_bp_availability_ingestion b SET status = #{toStatus}, version = version + 1 "
            + "WHERE b.id = #{id} AND b.status = #{fromStatus} AND b.deleted_flag = 0 "
            + "AND EXISTS (SELECT 1 FROM sys_user u WHERE u.id = b.created_by "
            + "AND u.tenant_id = #{tenantId} AND u.deleted_flag = 0)")
    int updateStatusForTenant(@Param("id") Long id, @Param("tenantId") String tenantId,
                              @Param("fromStatus") String fromStatus, @Param("toStatus") String toStatus);

    /** 解析結果保存をtenant付きでCAS更新する。 */
    @Update("UPDATE t_bp_availability_ingestion b SET status = #{status}, extracted_text = #{extractedText}, "
            + "parsed_json = #{parsedJson}, ai_provider = #{aiProvider}, ai_model = #{aiModel}, "
            + "version = version + 1 "
            + "WHERE b.id = #{id} AND b.status = '抽出中' AND b.deleted_flag = 0 "
            + "AND EXISTS (SELECT 1 FROM sys_user u WHERE u.id = b.created_by "
            + "AND u.tenant_id = #{tenantId} AND u.deleted_flag = 0)")
    int updateParsedForTenant(@Param("id") Long id, @Param("tenantId") String tenantId,
                              @Param("status") String status, @Param("extractedText") String extractedText,
                              @Param("parsedJson") String parsedJson, @Param("aiProvider") String aiProvider,
                              @Param("aiModel") String aiModel);

    // 失敗行の手入力一時保存は「要確認」へ戻す（#1188）。確定済・却下の上書きはしない。
    // 画面が開いた時の version を条件に CAS し、古い画面からの保存は 0 件にする（#1694）。
    @Update("UPDATE t_bp_availability_ingestion b SET status = '要確認', error_message = NULL, "
            + "parsed_json = #{parsedJson}, review_note = #{reviewNote}, version = version + 1 "
            + "WHERE b.id = #{id} AND b.deleted_flag = 0 AND b.status IN ('要確認','失敗') "
            + "AND b.version = #{expectedVersion} "
            + "AND EXISTS (SELECT 1 FROM sys_user u WHERE u.id = b.created_by "
            + "AND u.tenant_id = #{tenantId} AND u.deleted_flag = 0)")
    int updateReviewForTenant(@Param("id") Long id, @Param("tenantId") String tenantId,
                              @Param("parsedJson") String parsedJson, @Param("reviewNote") String reviewNote,
                              @Param("expectedVersion") Integer expectedVersion);

    @Update("UPDATE t_bp_availability_ingestion b SET status = '確定済', converted_availability_id = #{availabilityId}, "
            + "review_note = #{reviewNote}, version = version + 1 "
            + "WHERE b.id = #{id} AND b.status IN ('要確認','失敗') "
            + "AND b.converted_availability_id IS NULL AND b.deleted_flag = 0 "
            + "AND b.version = #{expectedVersion} "
            + "AND EXISTS (SELECT 1 FROM sys_user u WHERE u.id = b.created_by "
            + "AND u.tenant_id = #{tenantId} AND u.deleted_flag = 0)")
    int confirmForTenant(@Param("id") Long id, @Param("tenantId") String tenantId,
                         @Param("availabilityId") Long availabilityId, @Param("reviewNote") String reviewNote,
                         @Param("expectedVersion") Integer expectedVersion);

    @Update("UPDATE t_bp_availability_ingestion b SET status = '却下', error_message = #{reason}, "
            + "version = version + 1 "
            + "WHERE b.id = #{id} AND b.deleted_flag = 0 AND b.status IN ('取込待ち','抽出中','要確認','失敗') "
            + "AND EXISTS (SELECT 1 FROM sys_user u WHERE u.id = b.created_by "
            + "AND u.tenant_id = #{tenantId} AND u.deleted_flag = 0)")
    int rejectForTenant(@Param("id") Long id, @Param("tenantId") String tenantId,
                        @Param("reason") String reason);

    // 解析中に却下された取込を、遅れて届いた解析失敗で「失敗」に戻さない（#1694）。
    @Update("UPDATE t_bp_availability_ingestion b SET status = '失敗', error_message = #{message}, "
            + "version = version + 1 "
            + "WHERE b.id = #{id} AND b.deleted_flag = 0 AND b.status = '抽出中' "
            + "AND EXISTS (SELECT 1 FROM sys_user u WHERE u.id = b.created_by "
            + "AND u.tenant_id = #{tenantId} AND u.deleted_flag = 0)")
    int updateFailedForTenant(@Param("id") Long id, @Param("tenantId") String tenantId,
                              @Param("message") String message);

    /**
     * 孤児ファイル清掃用：却下以外の論理削除されていないジョブの stored_file_name を取得する。
     */
    @Select("SELECT stored_file_name FROM t_bp_availability_ingestion " +
            "WHERE deleted_flag = 0 AND status != '\u5374\u4e0b' AND stored_file_name IS NOT NULL")
    List<String> selectAllStoredFileNames();

    @Select("SELECT b.* FROM t_bp_availability_ingestion b "
            + "JOIN sys_user u ON u.id = b.created_by AND u.deleted_flag = 0 "
            + "WHERE b.deleted_flag = 0 AND b.status IN ('確定済','却下') "
            + "AND b.updated_at < #{cutoff} AND b.extracted_text IS NOT NULL "
            + "AND u.tenant_id = #{tenantId} ORDER BY b.updated_at, b.id")
    List<BpAvailabilityIngestion> selectExpiredWithTextForTenant(@Param("tenantId") String tenantId,
                                                                  @Param("cutoff") LocalDateTime cutoff);

    @Update("UPDATE t_bp_availability_ingestion b SET extracted_text = NULL, content_hash = NULL, "
            + "version = version + 1 "
            + "WHERE b.id = #{id} AND b.deleted_flag = 0 "
            + "AND EXISTS (SELECT 1 FROM sys_user u WHERE u.id = b.created_by "
            + "AND u.tenant_id = #{tenantId} AND u.deleted_flag = 0)")
    int clearExtractedTextForTenant(@Param("id") Long id, @Param("tenantId") String tenantId);
}
