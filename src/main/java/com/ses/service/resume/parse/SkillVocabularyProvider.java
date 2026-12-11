package com.ses.service.resume.parse;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.SkillTag;
import com.ses.entity.SkillTagAlias;
import com.ses.mapper.SkillTagAliasMapper;
import com.ses.mapper.SkillTagMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * スキル名の辞書（同梱辞書＋{@code m_skill_tag}＋承認済みの {@code t_skill_tag_alias}）を組み立てる。
 * DB を読めないときは同梱辞書だけで続ける（解析を止めない）。
 */
@Slf4j
@Component
public class SkillVocabularyProvider {

    static final String DEFAULT_TENANT = "default";

    private final SkillTagMapper skillTagMapper;
    private final SkillTagAliasMapper skillTagAliasMapper;

    @Autowired
    public SkillVocabularyProvider(SkillTagMapper skillTagMapper,
                                   @Autowired(required = false) SkillTagAliasMapper skillTagAliasMapper) {
        this.skillTagMapper = skillTagMapper;
        this.skillTagAliasMapper = skillTagAliasMapper;
    }

    public SkillNameNormalizer current() {
        SkillNameNormalizer base = SkillNameNormalizer.defaultInstance();
        try {
            List<SkillTag> tags = skillTagMapper.selectList(new LambdaQueryWrapper<SkillTag>());
            if (tags == null) {
                return base;
            }
            List<String> names = new ArrayList<>();
            Map<Long, String> nameById = new HashMap<>();
            for (SkillTag tag : tags) {
                if (tag != null && tag.getSkillName() != null) {
                    names.add(tag.getSkillName());
                    nameById.put(tag.getId(), tag.getSkillName());
                }
            }
            Map<String, String> aliases = new LinkedHashMap<>();
            if (skillTagAliasMapper != null) {
                for (SkillTagAlias alias : approvedAliases(skillTagAliasMapper, LocalDate.now())) {
                    String canonical = nameById.get(alias.getCanonicalSkillId());
                    if (canonical != null && alias.getAliasName() != null) {
                        aliases.put(alias.getAliasName(), canonical);
                    }
                }
            }
            return base.withMaster(names, aliases);
        } catch (RuntimeException e) {
            log.warn("スキルマスタを読めないため同梱辞書だけで解析します: {}", e.getMessage());
            return base;
        }
    }

    /** 既定テナントの、承認済みで有効期間内の別名。 */
    static List<SkillTagAlias> approvedAliases(SkillTagAliasMapper mapper, LocalDate date) {
        List<SkillTagAlias> rows = mapper.selectList(new LambdaQueryWrapper<SkillTagAlias>()
                .eq(SkillTagAlias::getTenantId, DEFAULT_TENANT)
                .eq(SkillTagAlias::getDeletedFlag, 0)
                .isNotNull(SkillTagAlias::getApprovedBy)
                .and(w -> w.isNull(SkillTagAlias::getValidFrom).or().le(SkillTagAlias::getValidFrom, date))
                .and(w -> w.isNull(SkillTagAlias::getValidTo).or().ge(SkillTagAlias::getValidTo, date)));
        return rows == null ? List.of() : rows;
    }
}
