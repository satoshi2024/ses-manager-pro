package com.ses.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.entity.EngineerCareer;
import com.ses.mapper.EngineerCareerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.EngineerCareerService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class EngineerCareerServiceImpl extends ServiceImpl<EngineerCareerMapper, EngineerCareer>
        implements EngineerCareerService {

    private final EngineerMapper engineerMapper;

    /**
     * #1692: 経歴の保存は要員行ロックの中で行う。変更申請の承認側も同じ行を
     * 競合確認の前に取るため、確認と全件差し替えの間にHRの保存が割り込んで
     * 消えることがない。
     */
    private void lockEngineer(Long engineerId) {
        if (engineerId == null || engineerMapper.selectByIdForUpdate(engineerId) == null) {
            throw BusinessException.of(404, "error.engineer.notFound");
        }
    }

    private EngineerCareer findOwnedOrThrow(Long engineerId, Long careerId) {
        EngineerCareer career = careerId == null ? null : getById(careerId);
        if (career == null || !engineerId.equals(career.getEngineerId())) {
            throw BusinessException.of(404, "error.engineerCareer.notFound");
        }
        return career;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveForEngineer(Long engineerId, EngineerCareer career) {
        lockEngineer(engineerId);
        career.setEngineerId(engineerId);
        return save(career);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateForEngineer(Long engineerId, Long careerId, EngineerCareer career) {
        lockEngineer(engineerId);
        findOwnedOrThrow(engineerId, careerId);
        career.setId(careerId);
        career.setEngineerId(engineerId);
        // #1696: 所有確認済みで更新0件は版の競合。404に化けさせず409にする。
        if (!updateById(career)) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeForEngineer(Long engineerId, Long careerId) {
        lockEngineer(engineerId);
        findOwnedOrThrow(engineerId, careerId);
        return removeById(careerId);
    }
}
