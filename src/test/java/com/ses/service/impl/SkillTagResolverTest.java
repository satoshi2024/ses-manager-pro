package com.ses.service.impl;

import com.ses.entity.SkillTag;
import com.ses.entity.SkillTagAlias;
import com.ses.mapper.SkillTagAliasMapper;
import com.ses.mapper.SkillTagMapper;
import com.ses.service.SkillTagResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class SkillTagResolverTest {

    @Mock
    private SkillTagMapper skillTagMapper;

    @InjectMocks
    private SkillTagResolver skillTagResolver;

    @Test
    void resolveOrCrate_createsNewTag() {
        when(skillTagMapper.selectList(any())).thenReturn(Collections.emptyList());

        skillTagResolver.resolveOrCreate("Java");

        verify(skillTagMapper).insert(any(SkillTag.class));
    }

    @Test
    void resolveOrCrate_returnsExistingTag() {
        SkillTag tag = new SkillTag();
        tag.setId(10L);
        tag.setSkillName("Java");
        when(skillTagMapper.selectList(any())).thenReturn(Collections.singletonList(tag));

        Long resolvedId = skillTagResolver.resolveOrCreate("Java");

        assertEquals(10L, resolvedId);
        verify(skillTagMapper, never()).insert(any(SkillTag.class));
    }

    @Test
    void resolveOrCreate_表記ゆれは既存タグに寄せる() {
        SkillTag tag = new SkillTag();
        tag.setId(20L);
        tag.setSkillName("Spring Boot");
        when(skillTagMapper.selectList(any())).thenReturn(Collections.singletonList(tag));

        assertEquals(20L, skillTagResolver.resolveOrCreate("SpringBoot3"));
        assertEquals(20L, skillTagResolver.resolveOrCreate("ＳｐｒｉｎｇＢｏｏｔ"));
        verify(skillTagMapper, never()).insert(any(SkillTag.class));
    }

    @Test
    void resolveOrCreate_承認済みの別名で既存タグに寄せる() {
        SkillTag tag = new SkillTag();
        tag.setId(30L);
        tag.setSkillName("社内FW");
        SkillTagAlias alias = new SkillTagAlias();
        alias.setId(1L);
        alias.setNormalizedAlias("社内フレームワーク");
        alias.setCanonicalSkillId(30L);
        alias.setApprovedBy(1L);
        SkillTagAliasMapper aliasMapper = mock(SkillTagAliasMapper.class);
        when(aliasMapper.selectList(any())).thenReturn(List.of(alias));
        ReflectionTestUtils.setField(skillTagResolver, "skillTagAliasMapper", aliasMapper);
        when(skillTagMapper.selectList(any())).thenReturn(Collections.singletonList(tag));
        when(skillTagMapper.selectById(30L)).thenReturn(tag);

        assertEquals(30L, skillTagResolver.resolveOrCreate("社内フレームワーク"));
        verify(skillTagMapper, never()).insert(any(SkillTag.class));
    }

    @Test
    void resolveOrCreate_辞書にある名前は正式な表記で作る() {
        when(skillTagMapper.selectList(any())).thenReturn(Collections.emptyList());

        skillTagResolver.resolveOrCreate("VUE");

        ArgumentCaptor<SkillTag> created = ArgumentCaptor.forClass(SkillTag.class);
        verify(skillTagMapper).insert(created.capture());
        assertEquals("Vue.js", created.getValue().getSkillName());
        assertEquals("その他", created.getValue().getCategory());
        org.junit.jupiter.api.Assertions.assertTrue(
                java.util.Set.of("言語", "FW", "DB", "クラウド", "OS", "ツール", "その他")
                        .contains(created.getValue().getCategory()),
                "既定カテゴリは m_skill_tag.category の ENUM 値であること");
    }

    @Test
    void resolveOrCreate_マスタ表記が辞書の正式名と違っても重複タグを作らない() {
        // マスタには Vue、辞書の正式名は Vue.js。Vue3 / Vue.js のどちらで確定しても既存の Vue に寄せる
        SkillTag tag = new SkillTag();
        tag.setId(40L);
        tag.setSkillName("Vue");
        when(skillTagMapper.selectList(any())).thenReturn(Collections.singletonList(tag));

        assertEquals(40L, skillTagResolver.resolveOrCreate("Vue3"));
        assertEquals(40L, skillTagResolver.resolveOrCreate("Vue.js"));
        verify(skillTagMapper, never()).insert(any(SkillTag.class));
    }

    @Test
    void resolveOrCreateDetailed_寄せたことを呼び出し側が感知できる() {
        SkillTag tag = new SkillTag();
        tag.setId(10L);
        tag.setSkillName("Java");
        when(skillTagMapper.selectList(any())).thenReturn(Collections.singletonList(tag));

        // 版番号付きは既存 Java へ寄せ、merged として返る（黙って寄せない）
        SkillTagResolver.ResolvedSkill merged = skillTagResolver.resolveOrCreateDetailed("Java17");
        assertEquals(10L, merged.skillId());
        assertEquals("Java", merged.tagName());
        org.junit.jupiter.api.Assertions.assertTrue(merged.merged());

        SkillTagResolver.ResolvedSkill exact = skillTagResolver.resolveOrCreateDetailed("Java");
        org.junit.jupiter.api.Assertions.assertFalse(exact.merged());
        verify(skillTagMapper, never()).insert(any(SkillTag.class));
    }

    @Test
    void appendMergeNote_長いメモと多い寄せでもメモを切り詰めない() {
        String memo = "あ".repeat(SkillTagResolver.REVIEW_NOTE_MAX_LENGTH);
        java.util.List<SkillTagResolver.ResolvedSkill> many = new java.util.ArrayList<>();
        for (int i = 0; i < 30; i++) {
            many.add(new SkillTagResolver.ResolvedSkill((long) i, "Skill" + i + "x", "Skill" + i, true));
        }

        String result = SkillTagResolver.appendMergeNote(memo, many, 500);

        // 確認者のメモは全文残り、寄せは空きに収まる要約として残る
        org.junit.jupiter.api.Assertions.assertTrue(result.startsWith(memo + "\nスキル名の寄せ: "));
        org.junit.jupiter.api.Assertions.assertTrue(result.length() <= 500);
        org.junit.jupiter.api.Assertions.assertTrue(result.contains("他"));
    }

    @Test
    void appendMergeNote_空きが最小の要約にも足りなければメモをそのまま返す() {
        String memo = "あ".repeat(500);
        java.util.List<SkillTagResolver.ResolvedSkill> one = java.util.List.of(
                new SkillTagResolver.ResolvedSkill(1L, "Java17", "Java", true));

        org.junit.jupiter.api.Assertions.assertEquals(memo,
                SkillTagResolver.appendMergeNote(memo, one, 500));
    }
}
