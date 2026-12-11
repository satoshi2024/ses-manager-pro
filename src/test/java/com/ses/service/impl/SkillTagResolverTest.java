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
    }
}
