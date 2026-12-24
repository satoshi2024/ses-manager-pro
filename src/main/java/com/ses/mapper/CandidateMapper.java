package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.entity.Candidate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CandidateMapper extends BaseMapper<Candidate> {

    @Select("""
            <script>
            SELECT c.* FROM t_candidate c
            WHERE c.tenant_id = #{tenantId} AND c.deleted_flag = 0
            <if test="name != null and name != ''">AND c.name LIKE CONCAT('%', REPLACE(REPLACE(REPLACE(#{name}, '!', '!!'), '%', '!%'), '_', '!_'), '%') ESCAPE '!'</if>
            <if test="stage != null and stage != ''">AND c.current_stage = #{stage}</if>
            <if test="skillKeyword != null and skillKeyword != ''">
              AND c.skill_summary LIKE CONCAT('%', REPLACE(REPLACE(REPLACE(#{skillKeyword}, '!', '!!'), '%', '!%'), '_', '!_'), '%') ESCAPE '!'
            </if>
            ORDER BY c.id DESC
            </script>
            """)
    Page<Candidate> selectPageForTenant(Page<Candidate> page,
                                        @Param("tenantId") String tenantId,
                                        @Param("name") String name,
                                        @Param("stage") String stage,
                                        @Param("skillKeyword") String skillKeyword);

    @Select("SELECT * FROM t_candidate WHERE tenant_id = #{tenantId} AND deleted_flag = 0 "
            + "AND next_action_date <= #{today} "
            + "AND current_stage NOT IN ('入社', '不採用', '内定辞退') "
            + "ORDER BY next_action_date ASC")
    java.util.List<Candidate> selectOverdueForTenant(@Param("tenantId") String tenantId,
                                                     @Param("today") java.time.LocalDate today);

    @Select("SELECT * FROM t_candidate WHERE id = #{id} AND tenant_id = #{tenantId} AND deleted_flag = 0")
    Candidate selectByIdForTenant(@Param("id") Long id, @Param("tenantId") String tenantId);

    /**
     * 重複候補の事前確認（#1149）。メールは大文字小文字と前後空白を無視し、電話は
     * ハイフン・空白・括弧を除いた数字列で比べる。どちらか一方だけの指定でも当たる行を返す。
     * 呼び出し側は正規化済みの値を渡す（メールは小文字化、電話は数字のみ）。
     */
    @Select("""
            <script>
            SELECT * FROM t_candidate
            WHERE tenant_id = #{tenantId} AND deleted_flag = 0
            <if test="excludeId != null">AND id != #{excludeId}</if>
            AND (
              <if test="email != null">LOWER(TRIM(contact_email)) = #{email}</if>
              <if test="email != null and phoneDigits != null">OR</if>
              <if test="phoneDigits != null">
                REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(contact_phone, '-', ''), ' ', ''), '　', ''), '(', ''), ')', '') = #{phoneDigits}
              </if>
            )
            ORDER BY id ASC
            </script>
            """)
    java.util.List<Candidate> selectDuplicatesForTenant(@Param("tenantId") String tenantId,
                                                        @Param("email") String email,
                                                        @Param("phoneDigits") String phoneDigits,
                                                        @Param("excludeId") Long excludeId);

    @Select("SELECT * FROM t_candidate WHERE id = #{id} AND tenant_id = #{tenantId} "
            + "AND deleted_flag = 0 FOR UPDATE")
    Candidate selectByIdForUpdateForTenant(@Param("id") Long id, @Param("tenantId") String tenantId);

    @Select("SELECT COUNT(*) FROM t_candidate WHERE tenant_id = #{tenantId} "
            + "AND converted_engineer_id = #{engineerId} AND deleted_flag = 0")
    long countByConvertedEngineerForTenant(@Param("engineerId") Long engineerId,
                                           @Param("tenantId") String tenantId);

    @Update("UPDATE t_candidate SET converted_engineer_id = #{engineerId}, version = version + 1 "
            + "WHERE id = #{candidateId} AND tenant_id = #{tenantId} AND converted_engineer_id IS NULL "
            + "AND version = #{expectedVersion} AND deleted_flag = 0")
    int linkConvertedEngineerForTenant(@Param("candidateId") Long candidateId,
                                       @Param("engineerId") Long engineerId,
                                       @Param("tenantId") String tenantId,
                                       @Param("expectedVersion") Integer expectedVersion);

    /** 部分更新。null の項目は書かない（既存の呼出元向け）。 */
    default int updateByIdForTenant(Candidate candidate, String tenantId, Integer expectedVersion) {
        return updateByIdForTenant(candidate, tenantId, expectedVersion, java.util.Set.of());
    }

    /**
     * 更新。null の項目は原則書かないが、{@code clearFields} に名前がある任意項目は null でも書き、
     * 編集画面で空にした値を未設定（NULL）へ戻す（#513）。clearFields に入れてよいのは
     * 下の SQL が列挙する任意項目名だけで、それ以外の名前は無視される。
     */
    @Update("""
            <script>
            UPDATE t_candidate
            <set>
              <if test="candidate.name != null">name = #{candidate.name},</if>
              <if test="candidate.contactEmail != null or clearFields.contains('contactEmail')">contact_email = #{candidate.contactEmail},</if>
              <if test="candidate.contactPhone != null or clearFields.contains('contactPhone')">contact_phone = #{candidate.contactPhone},</if>
              <if test="candidate.skillSummary != null or clearFields.contains('skillSummary')">skill_summary = #{candidate.skillSummary},</if>
              <if test="candidate.desiredRate != null or clearFields.contains('desiredRate')">desired_rate = #{candidate.desiredRate},</if>
              <if test="candidate.source != null or clearFields.contains('source')">source = #{candidate.source},</if>
              <if test="candidate.nextActionDate != null or clearFields.contains('nextActionDate')">next_action_date = #{candidate.nextActionDate},</if>
              <if test="candidate.remarks != null or clearFields.contains('remarks')">remarks = #{candidate.remarks},</if>
              version = version + 1
            </set>
            WHERE id = #{candidate.id} AND tenant_id = #{tenantId}
              AND version = #{expectedVersion} AND deleted_flag = 0
            </script>
            """)
    int updateByIdForTenant(@Param("candidate") Candidate candidate,
                            @Param("tenantId") String tenantId,
                            @Param("expectedVersion") Integer expectedVersion,
                            @Param("clearFields") java.util.Set<String> clearFields);

    @Update("UPDATE t_candidate SET current_stage = #{newStage}, version = version + 1 "
            + "WHERE id = #{candidateId} AND tenant_id = #{tenantId} "
            + "AND current_stage = #{currentStage} AND version = #{expectedVersion} AND deleted_flag = 0")
    int updateStageForTenant(@Param("candidateId") Long candidateId,
                             @Param("tenantId") String tenantId,
                             @Param("currentStage") String currentStage,
                             @Param("newStage") String newStage,
                             @Param("expectedVersion") Integer expectedVersion);

    @Update("UPDATE t_candidate SET deleted_flag = 1, version = version + 1 "
            + "WHERE id = #{candidateId} AND tenant_id = #{tenantId} "
            + "AND version = #{expectedVersion} AND deleted_flag = 0")
    int deleteByIdForTenant(@Param("candidateId") Long candidateId,
                            @Param("tenantId") String tenantId,
                            @Param("expectedVersion") Integer expectedVersion);
}
