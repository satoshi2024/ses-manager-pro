package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.FileSecurityMetadata;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface FileSecurityMetadataMapper extends BaseMapper<FileSecurityMetadata> {

    @Select("SELECT * FROM t_file_security_metadata WHERE tenant_id = #{tenantId} "
            + "AND stored_name = #{storedName} AND deleted_flag = 0 LIMIT 1")
    FileSecurityMetadata selectByStoredName(@Param("tenantId") String tenantId,
                                            @Param("storedName") String storedName);

    /**
     * 保存名の metadata の行の数（全 tenant・論理削除済みを含む）。登録されなかった実体の削除（{@code discardUnregistered}）が、行の
     * 無いことを確かめてから消すために使う（review rb-fe-a1 1a4fd48d 差分 P3-N1）。
     */
    @Select("SELECT COUNT(*) FROM t_file_security_metadata WHERE stored_name = #{storedName}")
    long countAnyByStoredName(@Param("storedName") String storedName);

    @Update("UPDATE t_file_security_metadata SET storage_state = #{storageState}, "
            + "scan_status = #{scanStatus}, scanned_at = #{scannedAt}, scanner_version = #{scannerVersion}, "
            + "rejection_reason = #{rejectionReason}, updated_at = CURRENT_TIMESTAMP "
            + "WHERE id = #{id} AND deleted_flag = 0")
    int updateScanResult(@Param("id") Long id,
                         @Param("storageState") String storageState,
                         @Param("scanStatus") String scanStatus,
                         @Param("scannedAt") LocalDateTime scannedAt,
                         @Param("scannerVersion") String scannerVersion,
                         @Param("rejectionReason") String rejectionReason);

    /**
     * 再検査で<b>検査できなかった</b>（UNAVAILABLE）結果を、まだ公開されていない行にだけ書く。同じ file の再検査が同時に動き、先に CLEAN で
     * 公開した後で後の方が「file が無い」ために UNAVAILABLE と判定すると、公開済みの行を隔離へ戻してしまう（file は published にあるのに
     * 誰も読めない）。ウイルスの疑いの行にも書かない（検査できなかったことで感染の判定を消すと、先に始まった古い定義の「安全」が公開でき、
     * 「全件の再検査」の対象にもなる）。0 件なら、公開されているか感染の判定がある（呼ぶ側が読み直して分ける）。ウイルスの判定（INFECTED）
     * には使わない（{@link #updateScanResult} で無条件に隔離へ戻す）。
     */
    @Update("UPDATE t_file_security_metadata SET storage_state = 'QUARANTINED', "
            + "scan_status = #{scanStatus}, scanned_at = #{scannedAt}, scanner_version = #{scannerVersion}, "
            + "rejection_reason = #{rejectionReason}, updated_at = CURRENT_TIMESTAMP "
            + "WHERE id = #{id} AND deleted_flag = 0 AND storage_state <> 'PUBLISHED' AND scan_status <> 'INFECTED'")
    int updateRescanRejected(@Param("id") Long id,
                             @Param("scanStatus") String scanStatus,
                             @Param("scannedAt") LocalDateTime scannedAt,
                             @Param("scannerVersion") String scannerVersion,
                             @Param("rejectionReason") String rejectionReason);

    /**
     * 再検査を始められなかった（実体が無い・処理できない）行に、試みた日時を書く。「全件の再検査」は古い試みから順に対象にするため、処理
     * できない行が先頭に居続けて、後の行が上限からあふれ続けない。公開済みの行と、ウイルスの疑いの行（判定を消さない）には書かない。
     */
    @Update("UPDATE t_file_security_metadata SET scanned_at = #{scannedAt}, rejection_reason = #{reason}, "
            + "updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND deleted_flag = 0 AND storage_state <> 'PUBLISHED' "
            + "AND scan_status <> 'INFECTED'")
    int markRescanAttempted(@Param("id") Long id, @Param("scannedAt") LocalDateTime scannedAt,
                            @Param("reason") String reason);

    /**
     * 再検査で安全と判定した file を公開する。検査を始めた時に読んだ行（{@code seenInfected}・{@code seenScannedAt}）の後で、同時に動いた
     * 別の再検査がウイルスの判定を書いていれば 0 件（古い定義の「安全」で、新しい定義の「ウイルス」を上書きしない）。
     */
    @Update("<script>UPDATE t_file_security_metadata SET storage_state = 'PUBLISHED', scan_status = 'CLEAN', "
            + "scanned_at = #{scannedAt}, scanner_version = #{scannerVersion}, rejection_reason = NULL, "
            + "updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND deleted_flag = 0 "
            + "<choose>"
            + "<when test='!seenInfected'>AND scan_status &lt;&gt; 'INFECTED'</when>"
            + "<when test='seenScannedAt == null'>AND (scan_status &lt;&gt; 'INFECTED' OR scanned_at IS NULL)</when>"
            + "<otherwise>AND (scan_status &lt;&gt; 'INFECTED' OR scanned_at = #{seenScannedAt})</otherwise>"
            + "</choose></script>")
    int publishAfterRescan(@Param("id") Long id, @Param("seenInfected") boolean seenInfected,
                           @Param("seenScannedAt") LocalDateTime seenScannedAt,
                           @Param("scannedAt") LocalDateTime scannedAt,
                           @Param("scannerVersion") String scannerVersion);

    @Update("UPDATE t_file_security_metadata SET deleted_flag = 1, updated_at = CURRENT_TIMESTAMP "
            + "WHERE id = #{id} AND tenant_id = #{tenantId} AND deleted_flag = 0")
    int markDeletedForTenant(@Param("id") Long id, @Param("tenantId") String tenantId);
}
