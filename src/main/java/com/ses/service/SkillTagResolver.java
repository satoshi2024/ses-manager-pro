package com.ses.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.SkillTag;
import com.ses.entity.SkillTagAlias;
import com.ses.mapper.SkillTagAliasMapper;
import com.ses.mapper.SkillTagMapper;
import com.ses.service.resume.parse.SkillNameNormalizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * スキル名文字列を m_skill_tag の skill_id に解決するユーティリティサービス。
 * 既存タグは正規化（trim・全半角・大文字小文字）で突合し、次に同梱のスキル辞書の表記ゆれ（{@code SpringBoot} と
 * {@code Spring Boot}、{@code Java17} と {@code Java} 等）と承認済みの別名（{@code t_skill_tag_alias}）で突合する。
 * どれにも当たらなければ、辞書にある名前は辞書の正式な表記で、それ以外は入力のまま '未分類' で新規作成する。
 * 外部データ（AIスキルシート解析・CSV取込等）からのスキル登録に使用する。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SkillTagResolver {

    private static final String DEFAULT_TENANT = "default";

    /**
     * レビューメモ（review_note、列は VARCHAR(500)）へ確認者が書ける上限。
     * 確定時に技能名の寄せを同じ欄へ追記するため、寄せの文の分を空けておく。
     * 上限を超えた入力は保存・確定の時点で拒否し、後から黙って切り詰めない。
     */
    public static final int REVIEW_NOTE_MAX_LENGTH = 400;

    private final SkillTagMapper skillTagMapper;

    /** 別名表。無い構成（一部のテスト）では別名での突合を行わない。 */
    @Autowired(required = false)
    private SkillTagAliasMapper skillTagAliasMapper;

    void setSkillTagAliasMapper(SkillTagAliasMapper skillTagAliasMapper) {
        this.skillTagAliasMapper = skillTagAliasMapper;
    }

    /**
     * 解決結果。{@code merged} は、提出された名前と違う既存タグへ寄せた（別名・版番号・
     * 承認済み別名）か、辞書の正式な表記で新規作成したことを示す。
     * 寄せること自体は仕様（タグの重複防止）だが、黙って行わず呼び出し側が感知できるようにする。
     * スキルシート取込では解析時に補正の注記で確認者に知らせ、確定時の寄せ（確認者が画面で
     * 書き直した名前の分）はレビューメモへ、案件取込もレビューメモへ、BP の要員化は備考へ残す。
     */
    public record ResolvedSkill(Long skillId, String inputName, String tagName, boolean merged) {
    }

    /**
     * 寄せたスキル名の一覧を、確認者が後から見られる 1 行の文にする（寄せが無ければ null）。
     * ログだけでは画面・取込結果から見えないため、呼び出し側はこれをレビューメモや備考へ残す。
     */
    public static String mergeNote(java.util.Collection<ResolvedSkill> resolved) {
        java.util.List<String> pairs = mergePairs(resolved);
        return pairs.isEmpty() ? null : "スキル名の寄せ: " + String.join("、", pairs);
    }

    private static java.util.List<String> mergePairs(java.util.Collection<ResolvedSkill> resolved) {
        java.util.LinkedHashSet<String> pairs = new java.util.LinkedHashSet<>();
        if (resolved != null) {
            for (ResolvedSkill r : resolved) {
                if (r != null && r.merged()) {
                    pairs.add("「" + r.inputName() + "」→「" + r.tagName() + "」");
                }
            }
        }
        return new java.util.ArrayList<>(pairs);
    }

    /**
     * 既存のメモへ {@link #mergeNote} を追記する。確認者が書いたメモは切り詰めず、
     * 寄せの文のほうを空きに収まるよう要約する（入る分だけ列挙し、残りは「他N件」、
     * 最小でも「スキル名の寄せ: N件」）。レビューメモは {@link #REVIEW_NOTE_MAX_LENGTH} で
     * 入力を止めているため、最小の要約が入る空きは常にある。空きがそれにも足りない場合
     * （備考が列いっぱいの BP 等）はメモをそのまま返し、寄せは警告ログに残す。
     */
    public static String appendMergeNote(String existing, java.util.Collection<ResolvedSkill> resolved,
                                         int maxLength) {
        java.util.List<String> pairs = mergePairs(resolved);
        if (pairs.isEmpty()) {
            return existing;
        }
        if (existing == null || existing.isBlank()) {
            return fitMergeNote(pairs, maxLength);
        }
        String head = existing.strip();
        int room = maxLength - head.length() - 1;
        String summary = "スキル名の寄せ: " + pairs.size() + "件";
        if (room < summary.length()) {
            log.warn("メモに空きが無いため技能名の寄せを追記できませんでした: {}", mergeNote(resolved));
            return existing;
        }
        return head + "\n" + fitMergeNote(pairs, room);
    }

    /** 寄せの文を {@code room} 文字以内に要約する（呼び出し側で最小の要約が入る空きを保証する）。 */
    private static String fitMergeNote(java.util.List<String> pairs, int room) {
        String full = "スキル名の寄せ: " + String.join("、", pairs);
        if (full.length() <= room) {
            return full;
        }
        for (int shown = pairs.size() - 1; shown >= 1; shown--) {
            String candidate = "スキル名の寄せ: " + String.join("、", pairs.subList(0, shown))
                    + "、他" + (pairs.size() - shown) + "件";
            if (candidate.length() <= room) {
                return candidate;
            }
        }
        return "スキル名の寄せ: " + pairs.size() + "件";
    }

    /**
     * スキル名を正規化して skill_id を返す。マスタに存在しない場合は新規作成する。
     *
     * @param skillName スキル名文字列（例: "react", "AWS"）
     * @return m_skill_tag の id
     */
    @Transactional(rollbackFor = Exception.class)
    public Long resolveOrCreate(String skillName) {
        return resolveOrCreateDetailed(skillName).skillId();
    }

    /** {@link #resolveOrCreate(String)} と同じ解決をし、寄せたかどうかも返す。 */
    @Transactional(rollbackFor = Exception.class)
    public ResolvedSkill resolveOrCreateDetailed(String skillName) {
        if (skillName == null || skillName.isBlank()) {
            throw new IllegalArgumentException("スキル名が空です");
        }
        String normalized = normalize(skillName);

        // 正規化名で全件照合（件数は多くないのでメモリ照合で十分）
        List<SkillTag> tags = skillTagMapper.selectList(new LambdaQueryWrapper<SkillTag>());
        SkillTag found = tags.stream()
                .filter(t -> normalize(t.getSkillName()).equals(normalized))
                .findFirst()
                .orElse(null);

        if (found != null) {
            return new ResolvedSkill(found.getId(), skillName, found.getSkillName(), false);
        }

        // 辞書の表記ゆれ（空白・記号・版番号・別名）で既存タグに寄せる。綴りの補正（推定）はここでは行わない。
        // マスタ側の表記も辞書の正式名へ寄せてから比べる。マスタに Vue があるときに Vue3 を確定すると、
        // 入力だけを寄せた正式名 Vue.js とマスタの Vue が一致せず、重複タグを作ってしまうため
        // （解析時は SkillVocabularyProvider.withMaster がマスタ表記を正式名にして同じことを避けている）。
        SkillNameNormalizer dictionary = SkillNameNormalizer.defaultInstance();
        SkillNameNormalizer.Resolution resolution = dictionary.resolve(skillName);
        boolean known = dictionary.isKnownExactly(skillName);
        String inputKey = SkillNameNormalizer.key(skillName);
        String canonicalKey = known ? SkillNameNormalizer.key(resolution.name()) : inputKey;
        found = tags.stream()
                .filter(t -> {
                    String tagKey = SkillNameNormalizer.key(t.getSkillName());
                    return tagKey.equals(inputKey) || tagKey.equals(canonicalKey);
                })
                .findFirst()
                .orElse(null);
        if (found == null && known) {
            found = tags.stream()
                    .filter(t -> t.getSkillName() != null && dictionary.isKnownExactly(t.getSkillName())
                            && SkillNameNormalizer.key(dictionary.resolve(t.getSkillName()).name())
                                    .equals(canonicalKey))
                    .findFirst()
                    .orElse(null);
        }
        if (found != null) {
            boolean merged = !normalize(found.getSkillName()).equals(normalized);
            if (merged) {
                // 別名・版番号で既存タグへ寄せたことは、後から追えるよう警告として残す
                log.warn("スキル名を既存タグへ寄せました: input={}, tag={}", skillName, found.getSkillName());
            }
            return new ResolvedSkill(found.getId(), skillName, found.getSkillName(), merged);
        }

        // 承認済みの別名
        Long aliased = resolveApprovedAlias(skillName);
        if (aliased != null) {
            String tagName = tags.stream().filter(t -> aliased.equals(t.getId()))
                    .map(SkillTag::getSkillName).findFirst().orElse(null);
            log.warn("スキル名を承認済み別名で既存タグへ寄せました: input={}, tag={}, skillId={}",
                    skillName, tagName, aliased);
            return new ResolvedSkill(aliased, skillName, tagName, true);
        }

        // 未登録 → 新規作成（辞書にある名前は正式な表記で作る）
        SkillTag newTag = SkillTag.builder()
                .skillName(known ? resolution.name() : skillName.trim())
                .category("未分類")
                .build();
        skillTagMapper.insert(newTag);
        boolean merged = !normalize(newTag.getSkillName()).equals(normalized);
        if (merged) {
            log.warn("スキル名を辞書の正式な表記で新規作成しました: input={}, tag={}",
                    skillName, newTag.getSkillName());
        } else {
            log.info("スキルタグを新規作成しました: name={}, id={}", newTag.getSkillName(), newTag.getId());
        }
        return new ResolvedSkill(newTag.getId(), skillName, newTag.getSkillName(), merged);
    }

    private Long resolveApprovedAlias(String skillName) {
        if (skillTagAliasMapper == null) {
            return null;
        }
        String normalized = aliasKey(skillName);
        LocalDate today = LocalDate.now();
        try {
            List<SkillTagAlias> aliases = skillTagAliasMapper.selectList(new LambdaQueryWrapper<SkillTagAlias>()
                    .eq(SkillTagAlias::getTenantId, DEFAULT_TENANT)
                    .eq(SkillTagAlias::getDeletedFlag, 0)
                    .isNotNull(SkillTagAlias::getApprovedBy)
                    .and(w -> w.isNull(SkillTagAlias::getValidFrom).or().le(SkillTagAlias::getValidFrom, today))
                    .and(w -> w.isNull(SkillTagAlias::getValidTo).or().ge(SkillTagAlias::getValidTo, today)));
            if (aliases == null) {
                return null;
            }
            return aliases.stream()
                    .filter(a -> a.getCanonicalSkillId() != null && normalized.equals(aliasKey(a.getNormalizedAlias())))
                    .sorted(Comparator.comparing(SkillTagAlias::getId, Comparator.nullsLast(Comparator.reverseOrder())))
                    .map(a -> skillTagMapper.selectById(a.getCanonicalSkillId()))
                    .filter(java.util.Objects::nonNull)
                    .map(SkillTag::getId)
                    .findFirst()
                    .orElse(null);
        } catch (RuntimeException e) {
            log.warn("スキル別名の照合に失敗したため別名を使わずに続けます: {}", e.getMessage());
            return null;
        }
    }

    /** 別名表の normalized_alias と同じ比較形（SkillGapTaxonomyResolver と同じ: NFKC・前後空白除去・大文字）。 */
    private static String aliasKey(String value) {
        return value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFKC).trim().toUpperCase(Locale.ROOT);
    }

    /**
     * スキル名を検索用に正規化する。
     * - 前後空白除去
     * - 全角英数字→半角
     * - 大文字→小文字
     */
    private String normalize(String s) {
        if (s == null) return "";
        String trimmed = s.trim();
        // 全角英数字・記号を半角に変換
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (char c : trimmed.toCharArray()) {
            if (c >= '！' && c <= '～') {
                sb.append((char) (c - '！' + '!'));
            } else if (c == '\u3000') {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.toString().toLowerCase();
    }
}
