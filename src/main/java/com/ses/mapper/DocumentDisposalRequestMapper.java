package com.ses.mapper;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Constants;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.document.DocumentDisposalListDTO;
import com.ses.entity.Document;
import com.ses.entity.DocumentDisposalRequest;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 文書廃棄申請Mapper。 */
@Mapper
public interface DocumentDisposalRequestMapper extends BaseMapper<DocumentDisposalRequest> {

    /**
     * 廃棄申請の一覧。文書側の条件（tenant・法人境界・論理削除）は {@code documents} で渡し、
     * 文書台帳の一覧と同じ母集団の文書の申請だけを返す。
     */
    @Select("<script>SELECT r.id, r.document_id, r.requested_by, r.reason, r.status, r.created_at, r.approved_at, "
            + "r.disposed_at, d.title AS document_title, d.document_no, d.document_type, d.retention_until, "
            + "COALESCE(NULLIF(u.real_name, ''), u.username) AS requester_name "
            + "FROM t_document_disposal_request r "
            + "JOIN (SELECT id, tenant_id, title, document_no, document_type, retention_until "
            + "FROM t_document ${ew.customSqlSegment}) d ON d.id = r.document_id "
            + "LEFT JOIN sys_user u ON u.id = r.requested_by AND u.tenant_id = d.tenant_id "
            + "WHERE r.deleted_flag = 0 "
            + "<if test='status != null'>AND r.status = #{status} </if>"
            + "<if test='requestId != null'>AND r.id = #{requestId} </if>"
            + "ORDER BY r.id DESC</script>")
    Page<DocumentDisposalListDTO> selectDisposalPage(Page<DocumentDisposalListDTO> page,
                                                     @Param(Constants.WRAPPER) Wrapper<Document> documents,
                                                     @Param("status") String status,
                                                     @Param("requestId") Long requestId);
}
