-- #829 契約書テンプレート: audience / paper_size / allowed_fields_json の追加とひな形3件の初期投入。
-- ひな形の条文は社内で法務確認した文面に差し替える前提（テンプレート名に明記）。
-- 法務未確認の文面が選択肢に出ないよう active_flag=0（無効）で投入し、
-- 法務確認後に管理者がテンプレート管理画面から有効化する。
-- 既存行は audience=NULL（顧客向け扱い）・paper_size=NULL（A4扱い）のまま残す。
ALTER TABLE m_contract_template
    ADD COLUMN audience VARCHAR(20) NULL COMMENT 'CUSTOMER:顧客向け / BP:BP向け（NULLは顧客向け扱い）',
    ADD COLUMN paper_size VARCHAR(10) NULL COMMENT 'A4/A5/B5（NULLはA4）',
    ADD COLUMN allowed_fields_json TEXT NULL COMMENT '本文で使う差し込み項目キーのJSON配列';

INSERT INTO m_contract_template (name, contract_type, html_content, version, active_flag, audience, paper_size, allowed_fields_json)
VALUES ('個別契約書（準委任・顧客向け）（ひな形・要法務確認）', '準委任', '<h1>個別契約書（準委任）</h1>
<p>{{partyAName}}（以下「甲」という。）と{{partyBName}}（以下「乙」という。）は、業務委託に関する基本契約に基づき、以下のとおり個別契約（以下「本契約」という。）を締結する。</p>
<table><tr><th>契約番号</th><td>{{contractNo}}</td><th>契約形態</th><td>{{contractType}}</td></tr>
<tr><th>契約日</th><td>{{contractDate}}</td><th>作業期間</th><td>{{workPeriod}}</td></tr></table>
<h2>第1条（業務内容）</h2>
<p>乙は甲に対し、次の業務（以下「本業務」という。）を提供する。</p>
<p>{{jobDescription}}</p>
<h2>第2条（作業場所・作業者）</h2>
<p>本業務の作業場所は{{workLocation}}とし、作業者は{{engineerInitialName}}とする。作業場所または作業者を変更する場合は、甲乙協議のうえ書面で定める。</p>
<h2>第3条（契約期間・更新）</h2>
<p>本契約の期間は{{workPeriod}}とする。自動更新は{{autoRenew}}ものとし、更新条件の詳細は基本契約の定めによる。</p>
<h2>第4条（対価・精算）</h2>
<table><tr><th>単価（月額・税別）</th><td>{{sellingPrice}}</td></tr>
<tr><th>精算幅</th><td>{{settlementRange}}</td></tr>
<tr><th>超過単価</th><td>{{overUnitPrice}}／時間</td></tr>
<tr><th>控除単価</th><td>{{deductionUnitPrice}}／時間</td></tr></table>
<p>実働時間が精算幅の上限を超えた場合は超過単価により加算し、下限に満たない場合は控除単価により減額する（上下割）。</p>
<h2>第5条（検査・支払）</h2>
<p>甲は、乙の業務提供について{{inspectionDueDate}}までに検査を完了する。甲は対価を{{paymentDueDate}}までに{{paymentMethod}}により支払う。</p>
<h2>第6条（秘密保持）</h2>
<p>甲および乙は、本契約に関連して知り得た相手方の秘密情報を、相手方の事前の書面による承諾なく第三者に開示または漏洩してはならない。</p>
<h2>第7条（解除）</h2>
<p>甲または乙は、相手方が本契約に違反し、相当期間を定めた催告後も是正されない場合、本契約を解除できる。</p>
<h2>第8条（協議）</h2>
<p>本契約に定めのない事項または解釈に疑義が生じた事項は、甲乙誠意をもって協議し解決する。</p>
<p>本契約の成立を証するため、本書を作成し、甲乙記名押印または電子署名のうえ各自保管する。</p>', 1, 0, 'CUSTOMER', 'A4', '["contractNo","contractType","contractDate","workPeriod","autoRenew","jobDescription","workLocation","settlementRange","overUnitPrice","deductionUnitPrice","paymentDueDate","paymentMethod","inspectionDueDate","sellingPrice","partyAName","partyBName","engineerInitialName"]');

INSERT INTO m_contract_template (name, contract_type, html_content, version, active_flag, audience, paper_size, allowed_fields_json)
VALUES ('個別契約書（準委任・BP向け）（ひな形・要法務確認）', '準委任', '<h1>個別契約書（準委任）</h1>
<p>{{partyAName}}（以下「甲」という。）と{{partyBName}}（以下「乙」という。）は、以下のとおり個別契約（以下「本契約」という。）を締結する。本書は、取引条件の明示を兼ねる。</p>
<h2>明示事項</h2>
<table><tr><th>契約番号</th><td>{{contractNo}}</td></tr>
<tr><th>契約日（発注日）</th><td>{{contractDate}}</td></tr>
<tr><th>業務内容</th><td>{{jobDescription}}</td></tr>
<tr><th>作業期間（役務提供期間）</th><td>{{workPeriod}}</td></tr>
<tr><th>作業場所</th><td>{{workLocation}}</td></tr>
<tr><th>作業者</th><td>{{engineerFullName}}</td></tr>
<tr><th>報酬額（月額・税別）</th><td>{{costPrice}}</td></tr>
<tr><th>精算幅</th><td>{{settlementRange}}</td></tr>
<tr><th>超過単価</th><td>{{overUnitPrice}}／時間</td></tr>
<tr><th>控除単価</th><td>{{deductionUnitPrice}}／時間</td></tr>
<tr><th>検査完了期日</th><td>{{inspectionDueDate}}</td></tr>
<tr><th>支払期日</th><td>{{paymentDueDate}}</td></tr>
<tr><th>支払方法</th><td>{{paymentMethod}}</td></tr>
<tr><th>自動更新</th><td>{{autoRenew}}</td></tr></table>
<h2>第1条（業務内容）</h2>
<p>乙は甲に対し、上記明示事項の業務内容に記載の業務（以下「本業務」という。）を提供する。乙は自己の裁量と責任において本業務を遂行し、甲は乙の作業者に対して直接の指揮命令を行わない。</p>
<h2>第2条（契約期間・更新）</h2>
<p>本契約の期間は{{workPeriod}}とする。自動更新は{{autoRenew}}ものとする。</p>
<h2>第3条（報酬・精算）</h2>
<p>報酬は上記明示事項のとおりとし、実働時間が精算幅の上限を超えた場合は超過単価により加算し、下限に満たない場合は控除単価により減額する（上下割）。</p>
<h2>第4条（検査・支払）</h2>
<p>甲は{{inspectionDueDate}}までに検査を完了し、報酬を{{paymentDueDate}}までに{{paymentMethod}}により支払う。支払に要する費用の負担は、法令に反しない範囲で甲乙の合意による。</p>
<h2>第5条（秘密保持）</h2>
<p>甲および乙は、本契約に関連して知り得た相手方の秘密情報を、相手方の事前の書面による承諾なく第三者に開示または漏洩してはならない。</p>
<h2>第6条（解除）</h2>
<p>甲または乙は、相手方が本契約に違反し、相当期間を定めた催告後も是正されない場合、本契約を解除できる。継続的業務委託の中途解除に際しては、法令の定めに従い事前予告等を行う。</p>
<h2>第7条（協議）</h2>
<p>本契約に定めのない事項または解釈に疑義が生じた事項は、甲乙誠意をもって協議し解決する。</p>
<p>本契約の成立を証するため、本書を作成し、甲乙記名押印または電子署名のうえ各自保管する。</p>', 1, 0, 'BP', 'A4', '["contractNo","contractDate","workPeriod","autoRenew","jobDescription","workLocation","settlementRange","overUnitPrice","deductionUnitPrice","paymentDueDate","paymentMethod","inspectionDueDate","costPrice","partyAName","partyBName","engineerFullName"]');

INSERT INTO m_contract_template (name, contract_type, html_content, version, active_flag, audience, paper_size, allowed_fields_json)
VALUES ('業務委託基本契約書（準委任）（ひな形・要法務確認）', '基本契約', '<h1>業務委託基本契約書（準委任）</h1>
<p>{{partyAName}}（以下「甲」という。）と{{partyBName}}（以下「乙」という。）は、業務委託に関する基本的事項について、以下のとおり契約（以下「本契約」という。）を締結する。</p>
<p>契約日：{{contractDate}}</p>
<h2>第1条（目的）</h2>
<p>本契約は、甲が乙に委託する業務に関する基本条件を定めることを目的とする。個別の業務内容、期間、対価等の条件は、別途締結する個別契約で定める。</p>
<h2>第2条（業務の遂行）</h2>
<p>乙は、善良な管理者の注意をもって業務を遂行する。業務の遂行方法は乙の裁量によるものとし、甲は乙の作業者に対して直接の指揮命令を行わない。</p>
<h2>第3条（対価・支払）</h2>
<p>対価、精算条件、検査および支払条件は個別契約で定める。</p>
<h2>第4条（秘密保持）</h2>
<p>甲および乙は、本契約および個別契約に関連して知り得た相手方の秘密情報を、相手方の事前の書面による承諾なく第三者に開示または漏洩してはならない。</p>
<h2>第5条（損害賠償）</h2>
<p>甲または乙は、本契約に違反して相手方に損害を与えた場合、その損害を賠償する責任を負う。賠償の範囲および上限は、法務確認のうえ本条に定める。</p>
<h2>第6条（契約期間・解除）</h2>
<p>本契約の有効期間および解除条件は、法務確認のうえ本条に定める。</p>
<h2>第7条（協議）</h2>
<p>本契約に定めのない事項または解釈に疑義が生じた事項は、甲乙誠意をもって協議し解決する。</p>
<p>本契約の成立を証するため、本書を作成し、甲乙記名押印または電子署名のうえ各自保管する。</p>', 1, 0, 'CUSTOMER', 'A4', '["contractDate","partyAName","partyBName"]');
