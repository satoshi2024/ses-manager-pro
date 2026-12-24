package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.entity.EngineerSkill;
import com.ses.entity.ProjectSkill;
import com.ses.entity.SkillTag;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.ProjectSkillMapper;
import com.ses.mapper.SkillTagMapper;
import com.ses.service.SkillTagService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.Serializable;

/**
 * スキルタグサービス実装クラス
 */
@Service
public class SkillTagServiceImpl extends ServiceImpl<SkillTagMapper, SkillTag> implements SkillTagService {

    /** 使用中チェック用（テストスライスでは未配置でも削除自体は動かす）。 */
    @Autowired(required = false)
    private EngineerSkillMapper engineerSkillMapper;

    @Autowired(required = false)
    private ProjectSkillMapper projectSkillMapper;

    /**
     * #1066: 要員・案件に付いているスキルは削除できない（FK違反の500にせず理由を返す）。
     * 打ち間違いで増えた未使用のスキルだけを画面から消せるようにする。
     */
    @Override
    public boolean removeById(Serializable id) {
        if (id != null) {
            Long engineerUses = engineerSkillMapper == null ? null
                    : engineerSkillMapper.selectCount(new LambdaQueryWrapper<EngineerSkill>()
                            .eq(EngineerSkill::getSkillId, id));
            Long projectUses = projectSkillMapper == null ? null
                    : projectSkillMapper.selectCount(new LambdaQueryWrapper<ProjectSkill>()
                            .eq(ProjectSkill::getSkillId, id));
            if ((engineerUses != null && engineerUses > 0) || (projectUses != null && projectUses > 0)) {
                throw BusinessException.of(409, "error.skillTag.inUse");
            }
        }
        return super.removeById(id);
    }
}
