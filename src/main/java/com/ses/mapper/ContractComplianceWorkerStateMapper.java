package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.ContractComplianceWorkerState;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ContractComplianceWorkerStateMapper extends BaseMapper<ContractComplianceWorkerState> {

    /**
     * state行が無ければ作り、あればその行のlockだけを取る（#1021）。
     * 無い行への SELECT ... FOR UPDATE は gap lock になり、並行のINSERTとdeadlockするため、
     * lockの前に必ずこれで行を用意する。
     */
    @Insert("INSERT INTO t_contract_compliance_worker_state (tenant_id, contract_id, worker_id, version) "
            + "VALUES (#{tenantId}, #{contractId}, #{workerId}, 0) "
            + "ON DUPLICATE KEY UPDATE id = id")
    int ensureRow(@Param("tenantId") String tenantId, @Param("contractId") Long contractId,
                  @Param("workerId") Long workerId);
}
