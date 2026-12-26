package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.DocumentLink;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 文書業務リンクMapper。 */
@Mapper
public interface DocumentLinkMapper extends BaseMapper<DocumentLink> {

    /** 現在スコープ内の資産貸与証跡・紛失インシデント文書IDをSQL母集団として取得する。 */
    @Select("""
            <script>
            SELECT DISTINCT dl.document_id
            FROM t_document_link dl
            JOIN t_document d ON d.id = dl.document_id AND d.deleted_flag = 0
            WHERE dl.deleted_flag = 0
              AND (
                (
                  dl.target_type = 'ASSET_ASSIGNMENT'
                  AND EXISTS (
                    SELECT 1 FROM t_asset_assignment aa
                    WHERE aa.id = dl.target_id AND aa.deleted_flag = 0
                      AND aa.asset_id IN
                      <foreach collection="assetIds" item="assetId" open="(" separator="," close=")">#{assetId}</foreach>
                  )
                )
                OR (
                  dl.target_type = 'ASSET_LOST_INCIDENT'
                  AND EXISTS (
                    SELECT 1 FROM t_asset_lost_incident li
                    WHERE li.id = dl.target_id AND li.deleted_flag = 0
                      AND li.asset_id IN
                      <foreach collection="assetIds" item="assetId" open="(" separator="," close=")">#{assetId}</foreach>
                  )
                )
              )
            </script>
            """)
    List<Long> selectDocumentIdsByAssetIds(@Param("assetIds") List<Long> assetIds);

    /** 要員本人のassignment証跡。返却後もassignment履歴に紐づく本人文書は保持する。 */
    @Select("""
            <script>
            SELECT DISTINCT dl.document_id
            FROM t_document_link dl
            JOIN t_asset_assignment aa ON aa.id = dl.target_id
            JOIN t_document d ON d.id = dl.document_id AND d.deleted_flag = 0
            WHERE dl.deleted_flag = 0 AND aa.deleted_flag = 0
              AND dl.target_type = 'ASSET_ASSIGNMENT'
              AND aa.assignee_type = 'ENGINEER'
              AND aa.assignee_id IN
              <foreach collection="engineerIds" item="engineerId" open="(" separator="," close=")">#{engineerId}</foreach>
            </script>
            """)
    List<Long> selectDocumentIdsByEngineerIds(@Param("engineerIds") List<Long> engineerIds);

    /**
     * 指定した業務エンティティ種別・IDにリンクされた文書IDを全て取得する。
     * 認可母集団の和集合計算に使用する（design §6.2）。
     */
    @Select("SELECT document_id FROM t_document_link WHERE target_type = #{targetType} "
            + "AND target_id = #{targetId} AND deleted_flag = 0")
    List<Long> findDocumentIdsByTarget(@Param("targetType") String targetType,
                                       @Param("targetId") Long targetId);

    @Select("SELECT document_id FROM t_document_link WHERE tenant_id = #{tenantId} AND target_type = #{targetType} "
            + "AND target_id = #{targetId} AND deleted_flag = 0")
    List<Long> findDocumentIdsByTargetForTenant(@Param("tenantId") String tenantId,
                                                @Param("targetType") String targetType,
                                                @Param("targetId") Long targetId);

    /**
     * 顧客ポータルの「契約書PDF」で渡してよい文書IDだけを、優先順に返す（#1207）。
     *
     * <p>契約へリンクされた文書には、本人へ渡す就業条件明示書・待遇明示書、社内の
     * 派遣元管理台帳、派遣先待遇情報の根拠資料など、顧客へ渡してはいけない物も
     * 混ざる。種別を見ずに最初の1件を返すとそれらが顧客へ渡るため、ここは
     * fail-closed の許可リストにする。許可するのは次の3系統だけ。
     * <ul>
     *   <li>署名済み契約書（{@code SIGNED_PDF}）。CloudSign締結完了artifactとして
     *       台帳へ登録される時点で締結済みが確定しており、台帳statusはDRAFTのまま
     *       運用されているため、取消・廃棄（CANCELLED / DISPOSED）だけを除く。</li>
     *   <li>確定済みの契約書（{@code CONTRACT} かつ CONFIRMED / AMENDED）。
     *       生成直後の未署名原本はDRAFTのため出ない。紙の契約書を確定登録した場合は出る。</li>
     *   <li>派遣先へ交付済みの個別契約書・派遣先通知書（CONFIRMED / AMENDED）。
     *       法定帳票は全項目・伏せ字・限定の3版が同じ契約へリンクされるため、
     *       交付記録（{@code t_document_delivery}）の {@code document_id} が指す
     *       全項目版で、実際に交付済み（DELIVERED）の物だけに限る。伏せ字・限定版は
     *       社内の閲覧区分用であり、顧客向けではない。</li>
     * </ul>
     * いずれも相手先が当該顧客（counterparty_type=CUSTOMER かつ counterparty_id一致）で、
     * 方向がOUTGOING、CLEANな版を持つ物だけ。条件を満たす物が無ければ空を返し、
     * 画面は「準備中」（ボタン非表示）になる。ContractMapperの
     * contractDocumentAvailable（EXISTS）も同じ条件でなければならない。
     */
    @Select("""
        SELECT d.id
        FROM t_document_link dl
        INNER JOIN t_document d ON d.id = dl.document_id AND d.deleted_flag = 0
            AND d.tenant_id IS NOT NULL AND d.tenant_id = #{tenantId}
        WHERE dl.tenant_id IS NOT NULL AND dl.tenant_id = #{tenantId}
          AND dl.target_type = 'CONTRACT' AND dl.target_id = #{contractId} AND dl.deleted_flag = 0
          AND d.counterparty_type = 'CUSTOMER' AND d.counterparty_id = #{customerId}
          AND d.direction = 'OUTGOING'
          AND (
            (d.document_type = 'SIGNED_PDF' AND d.status NOT IN ('CANCELLED', 'DISPOSED'))
            OR (d.document_type = 'CONTRACT' AND d.status IN ('CONFIRMED', 'AMENDED'))
            OR (d.document_type IN ('INDIVIDUAL_CONTRACT', 'DISPATCH_NOTICE')
                AND d.status IN ('CONFIRMED', 'AMENDED')
                AND EXISTS (
                    SELECT 1 FROM t_document_delivery dd
                    WHERE dd.tenant_id IS NOT NULL AND dd.tenant_id = #{tenantId}
                      AND dd.contract_id = #{contractId}
                      AND dd.document_id = d.id
                      AND dd.document_type = d.document_type
                      AND dd.delivery_status = 'DELIVERED'
                      AND (dd.generation_state IS NULL OR dd.generation_state = 'READY')
                      AND dd.deleted_flag = 0
                ))
          )
          AND EXISTS (
            SELECT 1 FROM t_document_version dv
            WHERE dv.document_id = d.id AND dv.scan_status = 'CLEAN' AND dv.deleted_flag = 0
              AND dv.tenant_id IS NOT NULL AND dv.tenant_id = #{tenantId}
          )
        ORDER BY CASE d.document_type
            WHEN 'SIGNED_PDF' THEN 0
            WHEN 'CONTRACT' THEN 1
            WHEN 'INDIVIDUAL_CONTRACT' THEN 2
            ELSE 3 END, d.id DESC
        """)
    List<Long> findPortalCustomerContractDocumentIds(@Param("tenantId") String tenantId,
                                                     @Param("contractId") Long contractId,
                                                     @Param("customerId") Long customerId);

    /**
     * 文書IDに紐づく全リンクを取得する。
     */
    @Select("SELECT * FROM t_document_link WHERE document_id = #{documentId} AND deleted_flag = 0")
    List<DocumentLink> findByDocumentId(@Param("documentId") Long documentId);

    @Select("SELECT * FROM t_document_link WHERE tenant_id = #{tenantId} "
            + "AND document_id = #{documentId} AND deleted_flag = 0")
    List<DocumentLink> findByDocumentIdForTenant(@Param("tenantId") String tenantId,
                                                 @Param("documentId") Long documentId);

    /**
     * link一意key（document_id, target_type, target_id）の既存行をlocking readで取得する（NF01 F3）。
     *
     * <p>{@code DocumentLinkCommandService} 専用。文書行をX lockし、insertが一意keyの重複で失敗した後にだけ呼ぶ
     * （行が必ずあるのでrecord lockだけを取る。未命中のlocking readは全文書共有の一意indexにgap lockを掛けるため使わない）。
     * tenantと論理削除の有無を問わず一意keyの行を返す（一意keyは論理削除済みの行も含むため）。返す列は照合に使う列だけに限る。</p>
     */
    @Select("SELECT id, tenant_id, document_id, target_type, target_id, deleted_flag FROM t_document_link "
            + "WHERE document_id = #{documentId} AND target_type = #{targetType} AND target_id = #{targetId} FOR UPDATE")
    DocumentLink selectByLinkKeyForUpdate(@Param("documentId") long documentId,
                                          @Param("targetType") String targetType,
                                          @Param("targetId") long targetId);

    /**
     * 文書と種別でリンク先をlocking readで取得する（#1471）。
     *
     * <p>文書登録（別transactionでcommit）の直後に呼出元の外枠transaction
     * （REPEATABLE READ snapshot）から通常SELECTで読むと、直前にcommitされた
     * link行が見えず保存期限が未確定のまま残る。文書行をX lockした後の
     * current readとして使う。未命中時は (document_id, target_type) の
     * 範囲にgap lockが掛かるが、同じ文書のlink書込みは文書行lockを先に取るため競合しない。</p>
     */
    @Select("SELECT * FROM t_document_link WHERE document_id = #{documentId} "
            + "AND target_type = #{targetType} AND deleted_flag = 0 ORDER BY id LIMIT 1 FOR UPDATE")
    DocumentLink selectByDocumentAndTargetForUpdate(@Param("documentId") Long documentId,
                                                    @Param("targetType") String targetType);
}
