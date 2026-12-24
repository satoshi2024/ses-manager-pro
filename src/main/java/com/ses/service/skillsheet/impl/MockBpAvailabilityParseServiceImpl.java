package com.ses.service.skillsheet.impl;

import com.ses.dto.bpavailability.ParsedBpAvailabilityDto;
import com.ses.dto.bpavailability.ReviewedBpAvailabilityDto;
import com.ses.service.skillsheet.BpAvailabilityParseService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
* AI を使わない場合の空き状況解析（規則解析）。クラス名は旧モック実装の名残。
*
* <p>以前はメールと関係ない固定値（M.M・モックBP株式会社・70万円・5年）を入れていたため、
* 確認者が直し忘れると存在しない要員が在庫に入る重大な問題があった（#1190）。
* 現在は原文から読み取れた項目だけを入れ、読めない項目は空欄にして手入力に回す。
* 値を推定・捏造しない。</p>
*/
@Slf4j
@Service
@ConditionalOnExpression("!'gemini'.equalsIgnoreCase('${ai.provider:mock}') &&!'openai-compatible'.equalsIgnoreCase('${ai.provider:mock}')")
public class MockBpAvailabilityParseServiceImpl implements BpAvailabilityParseService {

private static final Pattern TECH_SKILL = Pattern.compile(
"(?i)(?<![A-Za-z0-9])(Java|Python|PHP|Ruby|Go|Kotlin|Swift|Scala|Perl|COBOL|Fortran|"
+ "TypeScript|JavaScript|React|Vue|Angular|AWS|Azure|GCP|Docker|Kubernetes|"
+ "Spring Boot|Spring|MySQL|PostgreSQL|Oracle|MongoDB|SQL Server|Salesforce|SAP|"
+ "C\\+\\+|C#|\\.NET|PL/SQL|VBA)(?![A-Za-z0-9])");
private static final Pattern INITIAL_LABEL = Pattern.compile(
"(?:イニシャル|氏名|名前)\\s*[:：]\\s*([A-Z]\\.[A-Z]\\.?|[^\\s、，:：]{1,20})");
private static final Pattern INITIAL = Pattern.compile("(?<![A-Za-z])([A-Z]\\.[A-Z]\\.?)(?![A-Za-z])");
private static final Pattern COMPANY = Pattern.compile(
"([^\\s、，:：()（）]{1,30}(?:株式会社|有限会社|合同会社))");
private static final Pattern PRICE_YEN = Pattern.compile("([0-9][0-9,]*)\\s*円");
private static final Pattern PRICE_MAN = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*万(?:円)?");
private static final Pattern EXPERIENCE_LABEL = Pattern.compile(
"経験(?:年数)?\\s*[:：]?\\s*([0-9]{1,2})\\s*年");
private static final Pattern YEARS = Pattern.compile("(?<![0-9])([0-9]{1,2})\\s*年(?!\\s*[0-9])");
private static final Pattern DATE_JP = Pattern.compile(
"([0-9]{4})\\s*年\\s*([0-9]{1,2})\\s*月\\s*([0-9]{1,2})\\s*日");
private static final Pattern DATE_ISO = Pattern.compile(
"([0-9]{4})[-/]([0-9]{1,2})[-/]([0-9]{1,2})");

@Override
public ParsedBpAvailabilityDto parse(String extractedText) {
log.debug("MockBpAvailabilityParseServiceImpl: 規則解析を実行します（textLength={})",
extractedText!= null? extractedText.length(): 0);

ParsedBpAvailabilityDto dto = new ParsedBpAvailabilityDto();
ReviewedBpAvailabilityDto availability = new ReviewedBpAvailabilityDto();
List<String> warnings = new ArrayList<>();
warnings.add("自動解析なし（手入力）: 原文から読み取れた項目だけを入れています。"
+ "空欄は手入力し、内容を必ず確認してください。");

String text = extractedText == null? "": extractedText;
availability.setInitialName(initialName(text));
availability.setBpCompany(bpCompany(text));
availability.setUnitPrice(unitPrice(text));
availability.setExperienceYears(experienceYears(text));
availability.setAvailableFrom(availableFrom(text, warnings));
availability.setSkills(skills(text));
dto.setAvailability(availability);
dto.setWarnings(warnings);
return dto;
}

private static String initialName(String text) {
Matcher label = INITIAL_LABEL.matcher(text);
if (label.find()) {
return label.group(1).strip();
}
Matcher initial = INITIAL.matcher(text);
return initial.find()? initial.group(1): null;
}

private static String bpCompany(String text) {
Matcher company = COMPANY.matcher(text);
return company.find()? company.group(1).strip(): null;
}

private static Long unitPrice(String text) {
Matcher yen = PRICE_YEN.matcher(text);
if (yen.find()) {
try {
return Long.parseLong(yen.group(1).replace(",", ""));
} catch (NumberFormatException e) {
return null;
}
}
Matcher man = PRICE_MAN.matcher(text);
if (man.find()) {
return Math.round(Double.parseDouble(man.group(1)) * 10_000L);
}
return null;
}

private static Integer experienceYears(String text) {
Matcher label = EXPERIENCE_LABEL.matcher(text);
if (label.find()) {
return Integer.parseInt(label.group(1));
}
Matcher years = YEARS.matcher(text);
return years.find()? Integer.parseInt(years.group(1)): null;
}

private static String availableFrom(String text, List<String> warnings) {
LocalDate date = firstDate(text);
if (date!= null) {
return date.toString();
}
if (text.contains("即日") || text.contains("即時") || text.contains("即可")) {
// 「即日」を解析日の日付に置き換えると、確定が遅れたときに古い日付が残る。
// 空欄にして確認者に入力してもらう。
warnings.add("開始日は「即日」と書かれているため空欄にしました。確認画面で日付を入力してください。");
}
return null;
}

private static LocalDate firstDate(String text) {
Matcher jp = DATE_JP.matcher(text);
if (jp.find()) {
return toDate(jp.group(1), jp.group(2), jp.group(3));
}
Matcher iso = DATE_ISO.matcher(text);
if (iso.find()) {
return toDate(iso.group(1), iso.group(2), iso.group(3));
}
return null;
}

private static LocalDate toDate(String year, String month, String day) {
try {
return LocalDate.of(Integer.parseInt(year), Integer.parseInt(month), Integer.parseInt(day));
} catch (RuntimeException e) {
return null;
}
}

private static List<String> skills(String text) {
List<String> skills = new ArrayList<>();
Matcher skillMatcher = TECH_SKILL.matcher(text);
while (skillMatcher.find()) {
String skillName = skillMatcher.group(1);
boolean alreadyExists = skills.stream()
.anyMatch(s -> s.equalsIgnoreCase(skillName));
if (!alreadyExists) {
skills.add(skillName);
}
}
return skills;
}
}
