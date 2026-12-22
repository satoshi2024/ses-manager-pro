#!/usr/bin/env python3
"""納品物の SBOM（CycloneDX JSON 1.5）と、第三者の license の一覧を作る（ENT-AWS-P8）。

    python3 scripts/release/generate_sbom.py --jar <release の JAR> --version <版> --commit <12桁> \
        --image app=<OCI layout> --image migrator=<OCI layout> --image clamav=<OCI layout> --timestamp <ISO 8601 の UTC> --out <出力先> \
        --source-offer-provider=<提供元の会社名> --source-offer-address=<宛先> [--trial]

作る物: <出力先>/sbom/application.cdx.json（JAR の library と同梱の frontend・font）、sbom/image-<名前>.cdx.json（image の OS の package・
JRE・RDS の認証局の証明書の束 等）、THIRD-PARTY-NOTICES.txt、license-gaps.json（分からない license と、全文を含めていない物。報告のためで、納品物には入れない）。
正式の版（--trial なし）は、license の分からない物と、全文が要る license で全文の無い物が、license-allowances.json で人が許した物の他に
残れば、全ての出力を書いた後で失敗する。--trial は報告だけにする。正式の版は、一覧の 4 節の申し出の提供元の会社名と宛先が無ければ、何も
書かずに失敗する（--trial は置き換えの文にする）。

Python の標準 library だけを使う。network・docker・package の道具は使わない。読むのは、納品する JAR と OCI layout の byte 列と、repo の中の
5 つの表（bundled-components.json・maven-groups.txt・maven-licenses.json・license-allowances.json・image-licenses.json）と、image に入れる RDS の
証明書の束（infra/rds-ca）だけである。image の OS の package は、layout の層の中の package の一覧
（dpkg の status か apk の installed）を読む。dpkg-query の出力と同じ物で、納品する image そのものから取れる。dpkg の package の license は、
image の中のその package の /usr/share/doc/<package>/copyright に委ねる。license-allowances.json の delegations に利用者の決定がある時だけ、
license を LicenseRef-debian-copyright の 1 つにし、copyright が無い（空を含む）物と、決定の無い時は NOASSERTION と書く。copyright の中の
License: 欄と /usr/share/common-licenses/<名前> への参照は、package の一部の file・文書・packaging にだけ掛かることがあるので、license の
判断に使わず、property の ses:license-referenced に参考として残す。doc の dir か copyright の file が symbolic link の物は、行き先が image の
root の中の /usr/share/doc/<別の package>（の copyright）で、その package が dpkg の status の Source: で同じ source package の時だけ 1 段辿り、
出所に辿ったことを書く（他は辿らず、copyright が無いと数える）。apk の package は installed の L: 欄の license を書き、無ければ NOASSERTION と書く。
JAR の library の license は、JAR の中の pom.xml、maven-licenses.json（JAR の pom.xml に license が無い時の、Maven の repository の pom と親の pom の license。
試験が pom と照らす）、MANIFEST の Bundle-License、LICENSE の file の順に探し、どれも無ければ NOASSERTION と書く（推測で埋めない）。
選べる複数の license が宣言された物は、license-allowances.json の elections に人が選んだ 1 つを書いた時だけ、その license にする（宣言は
property の ses:license-declared に残す）。宣言が行と違えば失敗する。選んだ license が全文の決まった物（FIXED_TEXT）なら、その全文が一覧に
要る（別の license の file があるだけでは足りない）。
repo に置いた license の全文（公式の文。JAR の licenses/ の下に入る）は、bundled-components.json の licenseText と maven-licenses.json の
texts が指し、JAR の中の物を読む。licenses/ の下の file と表の参照は、過不足なく一致しなければならない。
JAR の中に含まれる別の pom.xml は、license が書かれていなければ、maven-licenses.json の nested の行（含める JAR と、根拠: その pom の
親の pom か、含める JAR の MANIFEST の Bundle-License。試験が照らす）に書かれた物だけを使い、無ければ NOASSERTION と書く。
Bundle-License を根拠にする行は、含まれる部品の groupId と版が含める JAR と同じ時だけ許す（bundle の宣言が同じ project の同じ版の
部品に及ぶという読みで、shade した別の project の部品には使えない）。
「<名前>-LICENSE」等の、JAR に含まれる別の物の license の file は、全文として一覧に写すが、その library の license の判断にも、全文の有無にも、
固定の文（FIXED_TEXT）の有無にも使わない。
同梱の物の licenseText（1 つの path か path の配列）と texts の文は、その license の文と読める物（全文の決まった物は FIXED_TEXT の印が全て
ある物、他は TEXTS の形がある物）だけを全文に数える。名前と link だけの文は、表示として写すだけで、全文に数えない。人が選んだ license は、
自分の文が選んだ license と読める時だけ全文があるとする。
source の入手の知らせ（利用者の決定 D7、2026-12-08）: license が GPL・LGPL・AGPL・EPL・MPL・CDDL・EUPL・CPL・OSL・Sleepycat の系統の物
（英国式の Licence の綴りも。人が選んだ物は選んだ license だけで数え、選ばなかった方は数えない。選んでいない物は、SPDX の id にできず
NOASSERTION にした元の名前も含め、1 つでも当たれば対象）と、image の OS の package（dpkg。license に依らず全て）・JRE・ClamAV は、source の
入手先が要る。JAR の library は maven-licenses.json の sources の行（同じ版の Maven Central の sources の JAR か上流の tag の URL）、dpkg の
package は dpkg の status の Source: 欄（無ければ package の名前と版。欄があって読めなければ作らない）から作る Ubuntu の source package の頁、
JRE は release の file の版から作る Eclipse Adoptium の公式の tag、ClamAV は base の image の版から作る上流の tag、apk の package は installed の
c: 欄（aports の commit）から作る aports の tree。入手先は SBOM の externalReferences と一覧の 4 節に書く。4 節には、提供元の書面の申し出
（どなたからの求めにも応じ、最後にこの版を提供した日から少なくとも 3 年（保守を提供する期間がそれより長ければ、その終わりまで）、対応する
source code の完全な写しを機械で読める形で、媒体と送付の実費を超えない費用で提供する）と、提供元の会社名と宛先を書く（利用者の決定 D8、
2026-12-08。--source-offer-provider と --source-offer-address で渡し、repo には書かない。正式の版は 2 つとも要り、試しは無い物を置き換えの
文にする）。入手先が無い物は license-gaps.json の missingSource に出し、正式の版を止める（許可の表では許せない）。library と同梱の物の入手先の
無い物は、JAR と表だけで決まるので、試しでも止める。表の使われない行と形の誤りも、試しでも失敗する。
ClamAV（公式の image は source から作って置くため、OS の package の一覧に出ない）の license は image-licenses.json の行（base の tag と同じ版の
上流の tag の COPYING.txt と COPYING/ の下の文。全文は JAR の licenses/ の下）の全てで、選ぶ物ではない（AND の expression）。UnRAR の license
（onlyWith が libclamunrar の行）は、image のどれかの層に libclamunrar の library がある時だけ入れ、有無を一覧と SBOM に書く。base の版が
表の版と違えば失敗する（版の分からない base は、NOASSERTION と入手先の無い物にする）。全文は、取った文を LF にした byte 列の SHA-256 を
表に固定し、JAR の file と照らす。libclamav に組み込まれた Rust の部品（crate）は image-licenses.json の clamav.crates（clamav_crates.py が、
署名を確かめた上流の release の tarball の Cargo.lock と .cargo/vendor から作る。crate ごとの license の式と全文と SHA-256）から、一覧の行と
clamav の component の下の component にする。表が無ければ license の分からない物と入手先の無い物にし（正式の版を止める）、表の形・数（Cargo.lock
の crate の数との対応）・全文の SHA-256・式と全文の対応が違えば、試しでも失敗する。libclamav に必ず組み込まれる Rust の標準 library
（Cargo.lock に載らない）は image-licenses.json の clamav.rustStandardLibrary（人が書く。license の式・著作権者と、既に一式にある全文。版は
記録が無いため書かない）から、一覧の行と clamav の component の下の component にする（crates と両方あるか、両方無い）。
ウイルスの定義（署名）は配布物に含めない: ClamAV の image のどれかの層に署名の file（CVD・CLD・CUD・cdiff と、clamav の dir の下の
定義の file。圧縮・固めた形の拡張子の内側も見る。名前に依らず先頭が CVD・CLD・CUD の header の物も）があれば、試しでも正式でも失敗する。
後の層で消した（whiteout）file も、下の層の blob として一式に入るので、層の libclamunrar と署名は、消した印を反映する前の全ての層の名前と
先頭で見る。
納品物（SBOM と一覧）には、人の決定を「提供元が確認（日付）」とだけ書き、確かめた人の名前と repo の表の名前を出さない。
"""
import argparse
import bz2
import hashlib
import io
import json
import lzma
import os
import posixpath
import re
import sys
import unicodedata
import uuid
import xml.etree.ElementTree as ElementTree
import zipfile
import zlib
from urllib.parse import quote

import oci_layout

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
NOASSERTION = "NOASSERTION"
NOT_INCLUDED = "全文を含めていない"
IMAGES = ("app", "migrator", "clamav")
# repo に置いた第三者の license の全文の置き場所（src/main/resources の下。JAR では BOOT-INF/classes/licenses/）
LICENSE_DIRECTORY = "licenses/"
# copyright が参照する、Debian・Ubuntu の base-files の /usr/share/common-licenses の file の名前。参照は package の一部の file・文書・
# packaging にだけ掛かることがある（libffi の packaging の GPL 等）ので、license には使わず、property の ses:license-referenced にだけ残す
COMMON_LICENSE = re.compile(r"/usr/share/common-licenses/([0-9A-Za-z_.+-]+)")
# image の OS の package の license を、image の中の各 package の copyright の file に委ねる時に書く名前（license-allowances.json の
# delegations に利用者の決定がある時だけ）。apk の package は installed の L: 欄の license を書くので、委ねない
DELEGATED = {"dpkg": "LicenseRef-debian-copyright"}
# source の入手先を知らせる license の系統（利用者の決定 D7。GPL・LGPL・AGPL・EPL・MPL・CDDL と、同じく copyleft の EUPL・CPL・OSL・
# Sleepycat）。SPDX の id・WITH の形・apk の L: の expression・書かれたままの名前（英国式の Licence の綴りも）のどれでも、系統の名前が 1 つでも
# 含まれれば当たる（広く当てる方が安全）
COPYLEFT = re.compile(r"(?<![a-z])(?:a?gpl|lgpl|epl|eupl|cpl|osl|mpl|cddl)(?:v?[0-9]|(?![a-z]))|sleepycat"
                      r"|(?:general|eclipse|european union|common|mozilla) public licen[cs]e|open software licen[cs]e"
                      r"|common development and distribution licen[cs]e", re.IGNORECASE)
# 一覧と失敗の文に書く系統の名前
COPYLEFT_FAMILIES = "GPL・LGPL・AGPL・EPL・MPL・CDDL・EUPL・CPL・OSL・Sleepycat"
# 一覧の 4 節の申し出に書く提供元の会社名と宛先を、試しで渡さなかった時の置き換えの文（利用者の決定 D8。正式の版は値が無ければ止まる）
OFFER_PLACEHOLDER = ("（正式の版では、提供元の会社名がここに入ります）", "（正式の版では、提供元の宛先がここに入ります）")
# 申し出の値に入れない文字の Unicode の分類（C0・C1 の制御文字、双方向の制御文字・幅の無い文字等の書式の文字、行と段落の区切り）。
# 一覧の表示を乱し、文の向きを変えて偽る余地を作らない
UNSAFE_CATEGORIES = ("Cc", "Cf", "Zl", "Zp")
# 一覧に書く実行環境の OS の名前（image の os-release の NAME。無ければ ID から）
OS_NAMES = {"ubuntu": "Ubuntu", "debian": "Debian", "alpine": "Alpine Linux"}
# image の OS の package の source の入手先（os-release の ID ごと。dpkg の status の Source: 欄の source package の名前と版で作る）。
# 他の ID は作れないので、入手先の無い物になる
DEB_SOURCE = {"ubuntu": "https://launchpad.net/ubuntu/+source/%s/%s"}
# apk の package の source の入手先（installed の c: 欄の aports の commit。APKBUILD は main/<origin> か community/<origin> の下）
APK_SOURCE = "https://gitlab.alpinelinux.org/alpine/aports/-/tree/%s"
# JRE の source の入手先（release の file の IMPLEMENTOR ごと。JAVA_RUNTIME_VERSION の「<版>+<build>」で作る。他の配布元は作れない）
JRE_SOURCE = {"Eclipse Adoptium": ("https://github.com/adoptium/temurin%(feature)s-binaries/releases/tag/jdk-%(tag)s",
                                   "https://github.com/adoptium/jdk%(feature)su/tree/jdk-%(plain)s_adopt")}
# ClamAV の source の入手先（上流の tag。base の image の版で作る）と、上流の release の source の tarball（libclamav に組み込む Rust の
# 部品（crate）の source（.cargo/vendor）を含む。tag には無い）
CLAMAV_SOURCE = "https://github.com/Cisco-Talos/clamav/tree/clamav-%s"
CLAMAV_TARBALL = "https://github.com/Cisco-Talos/clamav/releases/download/clamav-%s/clamav-%s.tar.gz"
# libclamav に組み込む Rust の部品（crate）の行（image-licenses.json の clamav.crates。clamav_crates.py が tarball から作る）。license は
# Cargo.toml の SPDX の式（古い「/」は OR に直した物）で、書ける id と例外はこの表の物だけ。全文は crate の vendor の license の file か、
# file の無い物と file が式を満たさない物は SPDX の標準の文（licenses/spdx-<SPDX の一覧の版>-<id>.txt）
CRATE_LICENSE_IDS = {"MIT", "Apache-2.0", "BSD-2-Clause", "BSD-3-Clause", "0BSD", "ISC", "Zlib", "Unlicense", "CC0-1.0", "MPL-2.0", "NCSA",
                     "Unicode-DFS-2016", "Unicode-3.0", "BSL-1.0"}
CRATE_EXCEPTIONS = {"LLVM-exception"}
# 組み込まない crate の理由（作る時だけに使う物・試験だけに使う物・他の OS や CPU だけの物・それらからだけ使われる物）
CRATE_EXCLUSIONS = ("proc-macro", "build-dependencies", "dev-dependencies", "other-target", "only-via-excluded")
CRATE_NAME = re.compile(r"\A[A-Za-z0-9_-]+\Z")
CRATE_VERSION = re.compile(r"\A[0-9]+\.[0-9]+\.[0-9]+(?:[-+][0-9A-Za-z.+-]+)?\Z")
CRATE_REGISTRY_SOURCE = "https://static.crates.io/crates/%s/%s-%s.crate"
CRATE_GIT_SOURCE = re.compile(r"\Ahttps://github\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/tree/[0-9a-f]{40}\Z")
SPDX_TEXT = re.compile(r"\Alicenses/spdx-[0-9]+\.[0-9]+\.[0-9]+-([A-Za-z0-9.-]+)\.txt\Z")
CRATE_TARGET = "x86_64-unknown-linux-musl"
# libclamav に必ず組み込まれる Rust の標準 library（std・core・alloc と、それらが使う部品。libclamav_rust は Rust の staticlib で、staticlib は
# 標準 library を中に入れる）。build に使った Rust の toolchain から入り、Cargo.lock に載らないため、crate の表（clamav.crates）とは別の行
# （image-licenses.json の clamav.rustStandardLibrary）にする。版は記録が無いため、番号を書かずに「ClamAV <版> の build に使われた版」と書く
# （推測しない。SBOM の component には version を書かない）。全文は、既に一式にある全文（ClamAV の license の文か crate の行が指す物）だけを指す
RUST_STD_NAME = "Rust の標準 library（std・core・alloc 等）"
RUST_STD_VERSION = "ClamAV %s の build に使われた版"
# license は、組み込まれる物の全体の式。std・core・alloc は MIT OR Apache-2.0 だが、一緒に必ず組み込まれる compiler_builtins（LLVM の
# compiler-rt から移した code を含む）は MIT AND Apache-2.0 WITH LLVM-exception 等を求めるため、全体を両方の条件にする。一覧と SBOM には
# この理由を書くので、表の式はこの値だけを受ける（式を変える時は、理由の文も直す）
RUST_STD_LICENSE = "MIT AND Apache-2.0 WITH LLVM-exception"
RUST_STD_LICENSE_REASON = ("std・core・alloc は MIT OR Apache-2.0 だが、一緒に組み込まれる compiler_builtins は MIT AND Apache-2.0 WITH "
                           "LLVM-exception 等を含むため、全体を両方の条件で示した")
RUST_STD_FIELDS = ("copyright", "license", "texts")
RUST_STD_TEXT_FIELDS = ("licenseText", "licenses", "sha256")
# crate の license の全文の中身から、その文の license を決める物（crate_text_licenses）。CRATE_READ_AS は reads_as（全文の決まった物と TEXTS
# の形）で見る物、CRATE_TEXT_MARKERS は、その文だけにある語句（小文字・空白を 1 つにした文で探す）で見る物
CRATE_READ_AS = ("Apache-2.0", "MIT", "BSD-3-Clause", "BSD-2-Clause", "CC0-1.0", "MPL-2.0")
CRATE_TEXT_MARKERS = (
    ("Apache-2.0 WITH LLVM-exception", ("llvm exceptions to the apache 2.0 license",)),
    ("0BSD", ("permission to use, copy, modify, and/or distribute this software for any purpose with or without fee is hereby granted.",)),
    ("ISC", ("permission to use, copy, modify, and/or distribute this software for any purpose with or without fee is hereby granted, provided "
             "that the above copyright notice and this permission notice appear in all copies",)),
    ("Zlib", ("this software is provided 'as-is'", "altered source versions must be plainly marked")),
    ("Unlicense", ("this is free and unencumbered software released into the public domain",)),
    ("Unicode-DFS-2016", ("unicode, inc. license agreement - data files and software",)),
    ("Unicode-3.0", ("unicode license v3",)),
    ("NCSA", ("university of illinois/ncsa open source license",)),
    ("BSL-1.0", ("boost software license - version 1.0",)),
)
# ClamAV の license の全文を取った所（上流の tag の COPYING.txt と COPYING/ の下の file。image-licenses.json の source はこの形で、版と tag の
# 中の path で作る）
CLAMAV_TEXT_SOURCE = "https://raw.githubusercontent.com/Cisco-Talos/clamav/clamav-%s/%s"
# image-licenses.json の license に書ける物: SPDX の id（下の SPDX の表の物と、SPDX の一覧にあり COPYING/ の文と同じ形の NCSA・curl）か、
# SPDX の id にできない物と版を文から決められない物の LicenseRef-<名前>
IMAGE_LICENSE_IDS = {"NCSA", "curl"}
LICENSE_REF = re.compile(r"\ALicenseRef-[A-Za-z0-9.-]+\Z")
# UnRAR の library（ClamAV の RAR 形式の展開。license に使い方の制限がある）。image にある時だけ、その license を一覧と SBOM に入れる
UNRAR_LIBRARY = re.compile(r"(?:\A|/)libclamunrar(?:_iface)?\.so(?:\.[0-9]+)*\Z")
# ClamAV のウイルスの定義（署名）の file。配布物に含めない（ClamAV の image にあれば、試しでも正式でも失敗する）。CVD・CLD・CUD と差分の
# cdiff はどこにあっても、他の定義の形（ClamAV の文書の Signatures の拡張子の一覧と、古い zmd・rmd、1.5 の外付けの署名の sign）は clamav の
# dir の下にある時に数える。名前は大文字と小文字を区別せず、圧縮・固めた形の拡張子（SIGNATURE_WRAPPERS）を外した内側の拡張子も見る。
# 名前に依らず、先頭が CVD・CLD・CUD の header（SIGNATURE_HEADER）の file と、gzip・xz・bzip2 で圧縮した物・tar の最初の file の先頭が
# その header の物も数える（zstd 等の標準の library で開けない圧縮の中は、名前だけで見る）
SIGNATURE_CONTAINERS = (".cvd", ".cld", ".cud", ".cdiff")
SIGNATURE_FILES = (".cfg", ".cat", ".crb", ".ftm", ".ndb", ".ndu", ".ldb", ".ldu", ".idb", ".cdb", ".cbc", ".pdb", ".gdb", ".wdb", ".hdb",
                   ".hsb", ".hdu", ".hsu", ".mdb", ".msb", ".mdu", ".msu", ".imp", ".yar", ".yara", ".fp", ".sfp", ".ign", ".ign2", ".pwdb",
                   ".info", ".zmd", ".rmd", ".sign")
SIGNATURE_WRAPPERS = (".gz", ".gzip", ".xz", ".bz2", ".zst", ".zstd", ".lz4", ".lzma", ".z", ".tgz", ".tar", ".zip", ".7z", ".sign")
SIGNATURE_HEADER = b"ClamAV-VDB:"
GZIP_MAGIC, XZ_MAGIC, NUL = bytes([0x1F, 0x8B]), bytes([0xFD]) + b"7zXZ" + bytes([0]), bytes([0])
# Maven Central の sources の JAR の URL（sources の行の URL がこの置き場所なら、coordinate の物と一字一句同じでなければならない）
MAVEN_CENTRAL = "https://repo1.maven.org/maven2/"
# 納品物（SBOM と一覧）に書く、人の決定の印（確かめた人の名前と repo の表の名前は出さない）
DECISION = "提供元が確認（%s）"
JRE_LICENSE = "opt/java/openjdk/legal/java.base/LICENSE"
# app と移行用の image の truststore の元（AWS が公開している Amazon RDS の認証局の証明書の束。repo に同梱し、SHA-256 を固定している）
RDS_CA, RDS_CA_README, TRUSTSTORE = "infra/rds-ca/global-bundle.pem", "infra/rds-ca/README.md", "app/rds-ca/rds-ca.p12"
LIBRARY = re.compile(r"\A(.+?)-(\d[\w.\-]*)\.jar\Z")
LICENSE_FILE = re.compile(r"\A(?:META-INF/)?(?:licen[sc]es?/[^/]+|(?:licen[sc]es?|notices?|copying)(?:[-._][^/]*)?)\Z", re.IGNORECASE)
# JAR に含まれる別の物の license の file（META-INF/FastDoubleParser-LICENSE・META-INF/misc_licenses.txt 等）。全文として写すだけで、
# その library の license の判断にも、その library 自身の全文にも、固定の文の有無にも数えない（複数の license を連ねた file の印を拾わない）
OTHER_LICENSE_FILE = re.compile(r"\A(?:META-INF/)?[^/]*[-_](?:licen[sc]es?|notices?|copying)(?:[-._][^/]*)?\Z", re.IGNORECASE)
COORDINATE = re.compile(r"\A[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+\Z")
# maven-licenses.json の nested の行の根拠（含まれる pom の親の pom か、含める JAR の MANIFEST の Bundle-License）。Bundle-License は、
# 含める bundle の OSGi の宣言がその bundle に含めた部品にも及ぶという読みなので、groupId と版が含める JAR と同じ部品にだけ許す
NESTED_EVIDENCE = ("pom", "Bundle-License")
# GNU の全文を含む LICENSE で GPL の版 2 だけと決めるための文（MySQL Connector/J の LICENSE の形）。全文そのものは選択を示さないので、
# 全文の前に、製品そのものを版 2 で出すと書いた文と、版 2 だけを選ぶと明示した文の両方が要る（elected_gnu_license）
GPL2_RELEASED = re.compile(r"\bthis (?:software|program|library) is released under version 2 of the gnu general public license\b")
GPL2_ONLY_ELECTION = re.compile(r"elects to use only the (?:gnu )?general public license,? version 2(?:\.0)?\b")
# GNU の license の全文の見出し（名前・版・日付）。版 2 までの「Version 2, June 1991」と、版 3 の「Version 3, 29 June 2007」の形
# （GPL-3・LGPL-3・AGPL-3）の両方を見出しと認め、最初の見出しが GPL の版 2 でなければ選択を読まない
GNU_TITLE = re.compile(r"\bgnu (lesser |library |affero )?general public license,? version ([0-9.]+), (?:[0-9]{1,2} )?([a-z]+) ([0-9]{4})\b")
# Universal FOSS Exception の全文の印（名前だけでは WITH の形にしない）
UNIVERSAL_FOSS_TEXT = ("the universal foss exception, version 1.0", "other foss", "interoperability")

# SPDX の id として書く物だけ。これ以外は名前で書く
SPDX = {
    "Apache-2.0", "MIT", "BSD-2-Clause", "BSD-3-Clause", "CC0-1.0", "EPL-1.0", "EPL-2.0", "GPL-2.0-only", "GPL-2.0-or-later",
    "GPL-3.0-only", "GPL-3.0-or-later", "LGPL-2.1-only", "LGPL-2.1-or-later", "LGPL-3.0-only", "LGPL-3.0-or-later",
    "MPL-1.1", "MPL-2.0", "IPA", "ISC", "Zlib", "OFL-1.1",
}
# SPDX の例外（「<license> WITH <例外>」の形でだけ書く。単独の license として並べない）
EXCEPTIONS = {"Classpath-exception-2.0", "Universal-FOSS-exception-1.0"}
# license の文が決まっていて、1つ含めれば足りる物（GNU の物は版ごと。only と or-later は同じ文）。MIT・BSD 等は、著作権の表示が物ごとに
# 違うため含めない
FIXED_TEXT = {
    "Apache-2.0": ("apache license", "terms and conditions for use, reproduction, and distribution"),
    "EPL-1.0": ("eclipse public license - v 1.0", "1. definitions"),
    "EPL-2.0": ("eclipse public license - v 2.0", "1. definitions"),
    "GPL-2.0": ("gnu general public license", "version 2, june 1991", "terms and conditions for copying"),
    "GPL-3.0": ("gnu general public license", "version 3, 29 june 2007", "terms and conditions"),
    "LGPL-2.1": ("gnu lesser general public license", "version 2.1, february 1999", "terms and conditions for copying"),
    "LGPL-3.0": ("gnu lesser general public license", "version 3, 29 june 2007"),
    # MPL-2.0 の全文も「version 1.1」を含む（1.5 の「version 1.1 or earlier」）ので、MPL-1.1 だけが定める「Commercial Use」も見る
    "MPL-1.1": ("mozilla public license", "version 1.1", "1. definitions", "commercial use"),
    "MPL-2.0": ("mozilla public license", "version 2.0", "1. definitions"),
    "CC0-1.0": ("cc0 1.0 universal", "statement of purpose"),
    "IPA": ("ipa font license agreement", "article 1"),
    "OFL-1.1": ("sil open font license", "version 1.1", "permission & conditions"),
}
# 再配布の時に全文を添えなくてよい物（正式の納品物で、全文が無くても止めない）
TEXT_NOT_REQUIRED = {"CC0-1.0"}
NAMES = {
    "apache-2.0": "Apache-2.0",
    "apache 2.0": "Apache-2.0",
    "apache license 2.0": "Apache-2.0",
    "apache license, version 2.0": "Apache-2.0",
    "the apache license, version 2.0": "Apache-2.0",
    "the apache software license, version 2.0": "Apache-2.0",
    "apache software license - version 2.0": "Apache-2.0",
    "mit": "MIT",
    "mit license": "MIT",
    "the mit license": "MIT",
    "bsd-2-clause": "BSD-2-Clause",
    "bsd-3-clause": "BSD-3-Clause",
    "edl 1.0": "BSD-3-Clause",
    "eclipse distribution license - v 1.0": "BSD-3-Clause",
    "epl 1.0": "EPL-1.0",
    "epl 2.0": "EPL-2.0",
    "eclipse public license - v 1.0": "EPL-1.0",
    "eclipse public license - v 2.0": "EPL-2.0",
    # Jakarta EE・GlassFish の表記。上流の source の SPDX-License-Identifier が「GPL-2.0 WITH Classpath-exception-2.0」（版 2 だけ）
    "gpl2 w/ cpe": "GPL-2.0-only WITH Classpath-exception-2.0",
    "mpl 1.1": "MPL-1.1",
    "mpl 2.0": "MPL-2.0",
    "public domain, per creative commons cc0": "CC0-1.0",
}
URLS = (
    ("apache.org/licenses/license-2.0", "Apache-2.0"),
    ("repository.jboss.org/licenses/apache-2.0", "Apache-2.0"),
    ("opensource.org/licenses/mit", "MIT"),
    ("opensource.org/licenses/bsd-2-clause", "BSD-2-Clause"),
    ("opensource.org/licenses/bsd-3-clause", "BSD-3-Clause"),
    # OSI の頁の単数形の URL（https://opensource.org/license/mit 等。slf4j の MANIFEST の Bundle-License）
    ("opensource.org/license/mit", "MIT"),
    ("opensource.org/license/bsd-2-clause", "BSD-2-Clause"),
    ("opensource.org/license/bsd-3-clause", "BSD-3-Clause"),
    ("opensource.org/license/apache-2-0", "Apache-2.0"),
    ("asm.ow2.io/license", "BSD-3-Clause"),
    ("eclipse.org/org/documents/edl-v10", "BSD-3-Clause"),
    ("eclipse.org/legal/epl-v10", "EPL-1.0"),
    ("eclipse.org/legal/epl-2.0", "EPL-2.0"),
    ("eclipse.org/legal/epl-v20", "EPL-2.0"),
    # GNU Classpath の license の頁（版 2 と例外の組。上と同じく上流の SPDX-License-Identifier に従う）
    ("gnu.org/software/classpath/license", "GPL-2.0-only WITH Classpath-exception-2.0"),
    ("mozilla.org/mpl/mpl-1.1", "MPL-1.1"),
    ("mozilla.org/mpl/2.0", "MPL-2.0"),
    ("mozilla.org/en-us/mpl/2.0", "MPL-2.0"),
    ("creativecommons.org/publicdomain/zero/1.0", "CC0-1.0"),
)
# LICENSE の file の文から分かる物。file に複数の license が並ぶ時は、最初に現れた物（その library 自身の物）を採る。GNU の物は版と
# 「or later」を別に見る（gnu_license）
TEXTS = (
    (r"gnu (?:lesser|library) general public license", "GNU"),
    (r"(?:gnu general public license version [0-9]|version [0-9] of\s+the gnu general public license)", "GNU"),
    (r"eclipse public license - v 2\.0", "EPL-2.0"),
    (r"eclipse public license - v 1\.0", "EPL-1.0"),
    (r"mozilla public license(?:,)? version 2\.0", "MPL-2.0"),
    (r"apache license[\s,]*version 2\.0", "Apache-2.0"),
    (r"permission is hereby granted, free of charge", "MIT"),
    # BSD-3-Clause は、同じ段落に「neither the name」の条項があり、BSD-4 の広告の条項（「advertising materials」）が無い形（BSD-4 の全文の
    # 4 番目の条項も「neither the name」なので、広告の条項で除かないと、広告の義務を落として BSD-3 と読む）
    (r"redistribution and use in source and binary forms(?!(?:(?!redistribution and use).){0,1200}advertising\s+materials)"
     r"(?:(?!redistribution and use).){0,1200}neither the name", "BSD-3-Clause"),
    # BSD-2-Clause は、同じ段落（次の「redistribution and use」まで）に、「neither the name」（BSD-3）・「advertising materials」（BSD-4 の
    # 広告の条項）・「endorse or promote」（古い形の BSD-3 と BSD-4 の名前の条項）のどれも無く、保証の否認がある形。どれかがあれば BSD-2 と
    # 読まない（文から license を決める道で、条項の多い license を BSD-2 として通さない）
    (r"redistribution\s+and\s+use\s+in\s+source\s+and\s+binary\s+forms"
     r"(?!(?:(?!redistribution\s+and\s+use).){0,1200}(?:neither\s+the\s+name|advertising\s+materials|endorse\s+or\s+promote))"
     r"(?:(?!redistribution\s+and\s+use).){0,1200}this\s+software\s+is\s+provided\s+by", "BSD-2-Clause"),
    (r"cc0\s+1\.0\s+universal", "CC0-1.0"),
)
GNU_NAME = re.compile(r"(?:\b|_)(?:a?l?gpl)(?:v?[0-9]|\b)|general public licen[cs]e|gnu\.org/licenses/", re.IGNORECASE)


class SbomError(Exception):
    """SBOM を作れない（推測で続けない）。"""


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def decode(data):
    try:
        text = data.decode("utf-8-sig")
    except UnicodeDecodeError:
        text = data.decode("latin-1")
    return text.replace("\r\n", "\n").replace("\r", "\n")


def gnu_license(text):
    """GNU の GPL・LGPL の名前か短い表示から、版と「only／or later」の両方が分かる時だけ SPDX の id にする。分からなければ NOASSERTION。

    license の全文そのものは、末尾の使い方の例に「or (at your option) any later version」を含むため、選んだ方の証拠にならない。
    """
    lowered = re.sub(r"\s+", " ", text.lower())
    if "affero" in lowered or "agpl" in lowered:
        return NOASSERTION
    lesser = bool(re.search(r"lesser|library|lgpl", lowered))
    version = re.search(r"(?:version|gpl|licen[sc]e|\bv)[\s,-]*v?([1-3])(?:\.([0-9]))?(?![0-9])", lowered)
    if not version:
        return NOASSERTION
    major, minor = version.group(1), version.group(2) or "0"
    number = "%s.%s" % (major, minor)
    if number not in (("2.0", "2.1", "3.0") if lesser else ("1.0", "2.0", "3.0")):
        return NOASSERTION
    later = bool(re.search(r"or (?:\(at your option\) )?(?:any )?later|-or-later|[0-9]\+", lowered))
    only = bool(re.search(r"\bonly\b", lowered))
    if later == only:
        return NOASSERTION
    identifier = "%s-%s-%s" % ("LGPL" if lesser else "GPL", number, "or-later" if later else "only")
    if identifier not in SPDX:
        return NOASSERTION
    if "classpath exception" in lowered or "classpath-exception" in lowered or re.search(r"\bw(?:ith|/) ?cpe\b", lowered):
        return identifier + " WITH Classpath-exception-2.0"
    if "universal foss exception" in lowered:
        return identifier + " WITH Universal-FOSS-exception-1.0"
    return identifier


def spdx_expression(name):
    """SPDX の id か、「<id> WITH <例外>」の形か。"""
    base, _, exception = name.partition(" WITH ")
    return base in SPDX and (not exception or exception in EXCEPTIONS)


def text_family(name):
    """全文の照合に使う名前（GNU の only と or-later は同じ文）。"""
    return re.sub(r"-(?:only|or-later)\Z", "", name.split(" WITH ")[0])


def parse_license_expression(text, ids=None, exceptions=None):
    """crate の license の SPDX の式を木にする（("id", 名前)・("with", 名前, 例外)・("and", [子])・("or", [子])）。WITH・AND・OR の順に強く結ぶ。
    書ける id と例外（既定は CRATE_LICENSE_IDS・CRATE_EXCEPTIONS）の他と、形の誤りは ValueError。"""
    ids = CRATE_LICENSE_IDS if ids is None else ids
    exceptions = CRATE_EXCEPTIONS if exceptions is None else exceptions
    tokens = re.findall(r"\(|\)|[^\s()]+", text or "")
    position = [0]

    def peek():
        return tokens[position[0]] if position[0] < len(tokens) else None

    def take():
        position[0] += 1
        return tokens[position[0] - 1]

    def chain(operator, lower):
        children = [lower()]
        while peek() == operator:
            take()
            children.append(lower())
        return children[0] if len(children) == 1 else (operator.lower(), children)

    def atom():
        token = take() if peek() is not None else None
        if token == "(":
            tree = chain("OR", lambda: chain("AND", atom))
            closing = take() if peek() is not None else None
            if closing != ")":
                raise ValueError("括弧が閉じていない")
            return tree
        if token not in ids:
            raise ValueError("書けない license の id: %r" % (token,))
        if peek() == "WITH":
            take()
            exception = take() if peek() is not None else None
            if exception not in exceptions:
                raise ValueError("書けない例外: %r" % (exception,))
            return ("with", token, exception)
        return ("id", token)

    tree = chain("OR", lambda: chain("AND", atom))
    if peek() is not None:
        raise ValueError("式の後に余分な語がある: %r" % (peek(),))
    return tree


def expression_leaf(tree):
    """式の葉（id か「id WITH 例外」）の名前。"""
    return tree[1] if tree[0] == "id" else "%s WITH %s" % (tree[1], tree[2])


def expression_covered(tree, covered):
    """式が、全文のある license の集合で満たされるか（AND は全て、OR はどれか）。"""
    if tree[0] in ("id", "with"):
        return expression_leaf(tree) in covered
    results = [expression_covered(child, covered) for child in tree[1]]
    return all(results) if tree[0] == "and" else any(results)


def expression_ids(tree):
    """式に現れる license の id（例外を除く）。"""
    if tree[0] in ("id", "with"):
        return [tree[1]]
    return [name for child in tree[1] for name in expression_ids(child)]


def normalized(name, url=""):
    """pom や MANIFEST に書かれた license の名前と URL を、SPDX の id（か WITH の形）、NOASSERTION、または書かれたままの名前にする。"""
    known = NAMES.get(re.sub(r"\s+", " ", (name or "")).strip().lower())
    if known:
        return known
    if name and spdx_expression(name):
        return name
    for text in (url or "", name or ""):
        bare = re.sub(r"\Ahttps?://(?:www\.)?", "", text.strip().lower())
        for prefix, spdx in URLS:
            # 名前の後に -0 の付く別の license（MIT-0 等）を当てない
            if bare.startswith(prefix) and not bare[len(prefix):].startswith("-0"):
                return spdx
    if GNU_NAME.search(name or "") or GNU_NAME.search(url or ""):
        return gnu_license("%s %s" % (name or "", url or ""))
    return (name or url or "").strip() or None


def from_manifest(manifest):
    """MANIFEST の Bundle-License（「<名前か URL>;link=...,...」。折返しは連結済み）。(license, 書かれたままの名前) を返す。"""
    match = re.search(r"^Bundle-License: (.+)$", manifest, re.MULTILINE)
    if not match:
        return [], []
    found, declared = [], []
    for clause in re.split(r",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", match.group(1)):
        parts = clause.split(";")
        name = parts[0].strip().strip('"')
        link = ""
        for part in parts[1:]:
            key, _, value = part.partition("=")
            if key.strip() == "link":
                link = value.strip().strip('"')
        value = normalized(name, link)
        if value and value not in found:
            found.append(value)
            declared.append(name or link)
    return found, declared


def from_text(text):
    lowered = text.lower()
    matches = []
    for pattern, spdx in TEXTS:
        match = re.search(pattern, lowered, re.DOTALL)
        if match:
            matches.append((match.start(), spdx))
    if not matches:
        return []
    found = min(matches)[1]
    if found == "GNU":
        # 全文（条項の見出しがある物）は、どちらを選んだかを示さない。短い表示だけを読む
        if "terms and conditions" in lowered:
            return [elected_gnu_license(lowered)]
        return [gnu_license(text)]
    return [found]


def elected_gnu_license(text):
    """GNU の全文を含む LICENSE の file で、次の全てが揃う時だけ GPL-2.0-only（Universal FOSS Exception の名前が前書きにあり、その全文も
    ある時は WITH の形）。1 つでも欠ければ NOASSERTION（全文の末尾の使い方の例は、選択の証拠にならない）。
    - 最初の全文の見出し（版 3 の「Version 3, 29 June 2007」の形も見出しと認める）が GPL の版 2（June 1991）で、Lesser・Library・Affero でない
    - その見出しより前（前書き）に、製品そのものを GPL の版 2 で出すと書いた文があり、その文に「later」が無い
    - 同じ前書きに、版 2 だけを選ぶと明示した文がある
    - 見出しから後に GPL-2.0 の全文の印（FIXED_TEXT）がある
    - 前書きに、書き表せない別の例外の名前が無い"""
    text = re.sub(r"\s+", " ", text.lower())
    title = GNU_TITLE.search(text)
    if not title or title.group(1) or title.group(2) not in ("2", "2.0") or (title.group(3), title.group(4)) != ("june", "1991"):
        return NOASSERTION
    preamble, body = text[:title.start()], text[title.start():]
    released = GPL2_RELEASED.search(preamble)
    if not released or "later" in re.split(r"[.:;] ", preamble[released.end():], maxsplit=1)[0]:
        return NOASSERTION
    if not GPL2_ONLY_ELECTION.search(preamble) or not all(marker in body for marker in FIXED_TEXT["GPL-2.0"]):
        return NOASSERTION
    if "exception" in re.sub(r"universal[ -]foss[ -]exception", "", preamble):
        return NOASSERTION
    if "universal foss exception, version 1.0" not in preamble:
        return "GPL-2.0-only"
    return "GPL-2.0-only WITH Universal-FOSS-exception-1.0" if all(marker in body for marker in UNIVERSAL_FOSS_TEXT) else NOASSERTION


def reads_as(text, name):
    """文が、その license の文と読めるか。全文の決まった物（FIXED_TEXT。GNU の物は版ごと）は、その全文の印が全てある時。他は TEXTS の
    形がある時（名前や link だけの文は読めない）。"""
    family = text_family(name)
    lowered = re.sub(r"\s+", " ", text.lower())
    if family in FIXED_TEXT:
        return all(marker in lowered for marker in FIXED_TEXT[family])
    return any(spdx == family and re.search(pattern, lowered, re.DOTALL) for pattern, spdx in TEXTS)


def crate_text_licenses(body):
    """crate の license の全文の file の文から分かる license（複数の文を並べた file は全て）。分からない物（著作権の表示だけ等）は空。
    LLVM の例外は、同じ file に Apache-2.0 の全文もある時だけ数え、他の license の文に含まれる語句で拾った物（ISC の中の 0BSD・NCSA の中の
    MIT）は除く。"""
    lowered = re.sub(r"\s+", " ", body.lower())
    found = {name for name in CRATE_READ_AS if reads_as(body, name)}
    found.update(name for name, markers in CRATE_TEXT_MARKERS if all(marker in lowered for marker in markers))
    if "Apache-2.0" not in found:
        found.discard("Apache-2.0 WITH LLVM-exception")
    if "ISC" in found:
        found.discard("0BSD")
    if "NCSA" in found:
        found.discard("MIT")
    return sorted(found)


def needs_source(licenses, declared=()):
    """source の入手先が要る license の組か（D7。選んだ物は選んだ後の license の組を渡す）。declared は、人が選んでいない物の宣言の元の名前
    （pom・MANIFEST の名前と URL。版の分からない GPL・AGPL 等で NOASSERTION にした物も、元の名前が系統なら対象にし、license の分からない物の
    許可で入手先の求めが消えないようにする）。"""
    return any(COPYLEFT.search(name) for name in list(licenses) + list(declared) if name and name != NOASSERTION)


def maven_sources_url(coordinate):
    group, artifact, version = coordinate.split(":")
    return "%s%s/%s/%s/%s-%s-sources.jar" % (MAVEN_CENTRAL, group.replace(".", "/"), artifact, version, artifact, version)


def license_entries(names):
    """CycloneDX 1.5 の licenses。全てが SPDX の id か WITH の形なら、1 つは id か expression、複数は OR の expression（pom に複数の
    license が並ぶのは、どれかを選べるという意味）。それ以外は license の object を並べる（SPDX の id でない物と LicenseRef- は名前で書く）。"""
    if all(spdx_expression(name) for name in names):
        if len(names) == 1 and " WITH " not in names[0]:
            return [{"license": {"id": names[0]}}]
        return [{"expression": " OR ".join(names)}]
    return [{"license": {"id": name}} if name in SPDX else {"license": {"name": name}} for name in names]


def property_list(**values):
    return [{"name": "ses:" + key.replace("_", "-"), "value": str(value)} for key, value in sorted(values.items()) if value is not None]


class Collected:
    """一覧・license の全文・不足を集める。"""

    def __init__(self):
        self.rows = []          # (分類, 名前, 版, license の list, 出所)
        self.texts = {}         # SHA-256 -> (文, [対象])
        self.own_text = set()   # 自分の license の文を持つ（名前, 版）
        self.fixed_sources = set()  # 固定の文の有無を見る文の SHA-256（別の物の license の file だけから来た文は見ない）
        self.elected = set()    # 人が選んだ license の物（分類, 名前, 版）
        self.own_bodies = {}    # （名前, 版）-> 自分の license の文の list（人が選んだ license と読めるかを見る）
        self.sources = {}       # （名前, 版）-> (license の list, source の入手先の URL の list)（D7 の対象の物）
        self.missing_sources = []  # source の入手先が要るのに無い物（分類・名前・版・license）
        self.managers = set()   # image の中にあった package の仕組み（dpkg・apk）と JRE・ClamAV（一覧の注と 4 節の前書きを、ある物だけに書く）
        self.systems = {}       # package の仕組み -> 実行環境の OS の名前の集合（一覧に書く）
        self.clamav = None      # ClamAV の license を表から書いたか（licensed）と UnRAR の library の path の list（unrar）。無ければ None

    def row(self, kind, name, version, licenses, source):
        self.rows.append((kind, name, version, tuple(licenses), source))

    def source(self, kind, owner, licenses, urls):
        """D7 の対象の物の source の入手先を記録する。urls が無ければ、入手先の無い物に足す（同じ物は 1 回）。"""
        if urls:
            self.sources[owner] = (list(licenses), list(urls))
            return list(urls)
        item = {"kind": kind, "name": owner[0], "version": owner[1], "license": list(licenses)}
        if item not in self.missing_sources:
            self.missing_sources.append(item)
        return None

    def text(self, owner, label, text, is_license=True, fixed=True):
        body = text.strip("\n").rstrip() + "\n"
        digest = sha256(body.encode("utf-8"))
        entry = self.texts.setdefault(digest, (body, []))
        entry[1].append("%s %s（%s）" % (owner[0], owner[1], label))
        if is_license:
            self.own_text.add(owner)
            self.own_bodies.setdefault(owner, []).append(body)
        if fixed:
            self.fixed_sources.add(digest)

    def included_fixed_texts(self):
        included = set()
        for digest, (body, _) in self.texts.items():
            if digest not in self.fixed_sources:
                continue
            lowered = re.sub(r"\s+", " ", body.lower())
            for spdx, markers in FIXED_TEXT.items():
                if all(marker in lowered for marker in markers):
                    included.add(spdx)
        return included


class LicenseTables:
    """人が選んだ license（license-allowances.json の elections）と、repo に置いた license の全文（JAR の licenses/ の下の file と、
    maven-licenses.json の texts）と、source の入手先（maven-licenses.json の sources）。使った物を覚え、使われない物は check_used で
    失敗にする（試しでも）。"""

    def __init__(self, elections=None, texts=None, files=None, sources=None):
        self.elections = elections or {}   # (分類, 名前, 版) -> 行
        self.texts = texts or {}           # coordinate -> [行]
        self.files = files or {}           # JAR の中の path（licenses/…）-> byte 列
        self.sources = sources or {}       # coordinate -> 行
        self.used_elections, self.used_texts, self.used_files, self.used_sources = set(), set(), set(), set()

    def elect(self, kind, name, version, licenses, collected):
        """(license, 選んだ行か None)。行があれば、宣言（今の license の組）が行の declared と同じ時だけ、選んだ 1 つにする。"""
        key = (kind, name, version)
        row = self.elections.get(key)
        if row is None:
            return list(licenses), None
        if list(licenses) != row["declared"]:
            raise SbomError("license-allowances.json の elections の declared が、今の宣言と違う（宣言が変わった時は人が選び直す）: %s %s（今 %s・行 %s）"
                            % (name, version, "・".join(licenses), "・".join(row["declared"])))
        self.used_elections.add(key)
        collected.elected.add(key)
        return [row["chosen"]], row

    def read(self, path, owner):
        """JAR の licenses/ の下の file の文。"""
        if not isinstance(path, str) or not path.startswith(LICENSE_DIRECTORY) or "/" in path[len(LICENSE_DIRECTORY):] or ".." in path:
            raise SbomError("license の全文の path は %s の直下の file（JAR の中の path）: %s（%s）" % (LICENSE_DIRECTORY, path, owner))
        if path not in self.files:
            raise SbomError("license の全文の file が無い（JAR の %s%s）: %s" % ("BOOT-INF/classes/", path, owner))
        self.used_files.add(path)
        return decode(self.files[path])

    def attach_texts(self, coordinate, owner, licenses, collected):
        """maven-licenses.json の texts の行（coordinate の library の license の全文を、repo に置いた公式の文で補う）を写す。"""
        for index, row in enumerate(self.texts.get(coordinate, [])):
            if row["license"] not in licenses:
                raise SbomError("maven-licenses.json の texts の license が、library の license に無い: %s（%s・library は %s）"
                                % (coordinate, row["license"], "・".join(licenses)))
            text = self.read(row["licenseText"], coordinate)
            if not reads_as(text, row["license"]):
                raise SbomError("maven-licenses.json の texts の全文が、その license の文と読めない: %s（%s・%s）" % (coordinate, row["license"], row["licenseText"]))
            self.used_texts.add((coordinate, index))
            collected.text(owner, "%s（%s）" % (row["licenseText"], row["source"]), text)

    def source_of(self, coordinate, owner, licenses, collected, kind="library", declared=()):
        """license が D7 の系統の物（needs_source。declared は人が選んでいない物の宣言の元の名前）の source の入手先の URL の list。要らない
        物は None。入手先の行（maven-licenses.json の sources。同梱の file には欄が無い）が無ければ None を返し、入手先の無い物（license-gaps.json
        の missingSource。試しでも止める）に足す。"""
        if not needs_source(licenses, declared):
            return None
        row = self.sources.get(coordinate) if coordinate else None
        if row is None:
            return collected.source(kind, owner, licenses, None)
        self.used_sources.add(coordinate)
        return collected.source(kind, owner, licenses, row["urls"])

    def check_used(self):
        unused = ["%s %s" % (key[1], key[2]) for key in sorted(set(self.elections) - self.used_elections)]
        if unused:
            raise SbomError("license-allowances.json の elections に、どの物にも当たらない行がある（版を上げた時は、人が宣言を見て選び直す）: " + "、".join(unused))
        unused = ["%s（%s）" % (coordinate, row["licenseText"]) for coordinate, rows in sorted(self.texts.items())
                  for index, row in enumerate(rows) if (coordinate, index) not in self.used_texts]
        if unused:
            raise SbomError("maven-licenses.json の texts に、JAR に無い library の行がある（版を上げた時は、その版の公式の文に直す）: " + "、".join(unused))
        unused = sorted(set(self.files) - self.used_files)
        if unused:
            raise SbomError("JAR の %s の下に、どの表も指さない license の file がある: %s" % (LICENSE_DIRECTORY, "、".join(unused)))
        unused = sorted(set(self.sources) - self.used_sources)
        if unused:
            raise SbomError("maven-licenses.json の sources に、license が %s の系統の library に当たらない行がある"
                            "（版を上げた時は、その版の入手先に直す）: %s" % (COPYLEFT_FAMILIES, "、".join(unused)))


def elected_source(source, row, declared_names):
    """一覧（THIRD-PARTY-NOTICES）に書く出所。宣言と、選んだ license と、人の決定の印を残す（確かめた人の名前と表の名前は出さない）。"""
    return "%s。宣言は %s で、%s を選んだ。%s" % (source or NOASSERTION, "・".join(declared_names), row["chosen"], DECISION % row["checkedOn"])


def election_note(row):
    """SBOM の ses:license-elected に書く物。"""
    return "%s。%s" % (row["chosen"], DECISION % row["checkedOn"])


# ---- JAR の library

def pom_license(inner, path):
    """(license, 版, 書かれたままの名前)。"""
    try:
        root = ElementTree.fromstring(inner.read(path))
    except ElementTree.ParseError:
        return [], None, []
    found, declared = [], []
    for element in root.findall("{*}licenses/{*}license"):
        name, url = (element.findtext("{*}name") or "").strip(), (element.findtext("{*}url") or "").strip()
        value = normalized(name, url)
        if value and value not in found:
            found.append(value)
            declared.append(name or url)
    version = (root.findtext("{*}version") or root.findtext("{*}parent/{*}version") or "").strip()
    return found, version or None, declared


def declared_note(licenses, declared):
    """GNU の物の版か「or later」が分からず NOASSERTION にした時、書かれていた名前を残す（推測では埋めない）。"""
    return "; ".join(declared) if NOASSERTION in licenses and any(declared) else None


def maven_component(group, artifact, version, licenses, source, file_name, digest=None, reference=None, declared=None, elected=None,
                    sources=None):
    purl = "pkg:maven/%s/%s@%s?type=jar" % (quote(group, safe="."), quote(artifact, safe=""), quote(version, safe=""))
    component = {
        "type": "library",
        "bom-ref": reference or purl,
        "group": group,
        "name": artifact,
        "version": version,
    }
    if digest:
        component["hashes"] = [{"alg": "SHA-256", "content": digest}]
    component["licenses"] = license_entries(licenses)
    component["purl"] = purl
    if sources:
        component["externalReferences"] = source_references(sources)
    component["properties"] = property_list(file=file_name, license_source=source, license_declared=declared, license_elected=elected)
    return component


def source_references(urls):
    """source の入手先（D7）。CycloneDX 1.5 には source-distribution の種類が無い（1.6 から）ので、distribution と注記で書く。"""
    return [{"type": "distribution", "url": url, "comment": "source の入手先"} for url in urls]


def chosen_license(tables, collected, name, version, licenses, declared):
    """人が選んだ license を当てる。(license, 選んだ行か None, ses:license-declared に書く物)。CycloneDX 1.5 の license には
    宣言と結論を分ける項目（acknowledgement は 1.6 から）が無いので、宣言は property に残す。"""
    chosen, row = tables.elect("library", name, version, licenses, collected)
    if row is None:
        return chosen, None, declared_note(licenses, declared)
    return chosen, row, "; ".join(declared if any(declared) else licenses)


def library_component(name, data, groups, used_groups, collected, pom_table=None, used_poms=None, tables=None):
    """pom_table は read_maven_licenses の結果（libraries: coordinate -> 行、nested: (含める JAR の coordinate, 含まれる pom の coordinate) -> 行）。
    使った行の鍵を used_poms に足す。tables は LicenseTables（人が選んだ license と、repo に置いた license の全文）。"""
    pom_table = {"libraries": {}, "nested": {}} if pom_table is None else pom_table
    libraries_table, nested_table = pom_table["libraries"], pom_table["nested"]
    used_poms = set() if used_poms is None else used_poms
    tables = LicenseTables() if tables is None else tables
    file_name = name.rsplit("/", 1)[1]
    parsed = LIBRARY.match(file_name)
    if not parsed:
        raise SbomError("library の名前から版を読めない: " + name)
    artifact, version = parsed.groups()
    try:
        inner = zipfile.ZipFile(io.BytesIO(data))
    except zipfile.BadZipFile:
        raise SbomError("library を開けない: " + name) from None
    entries = inner.namelist()
    poms = {}
    for entry in entries:
        match = re.match(r"\AMETA-INF/maven/([^/]+)/([^/]+)/pom\.xml\Z", entry)
        if match:
            poms[match.groups()] = entry
    own = [key for key in poms if key[1] == artifact]
    if len(own) > 1:
        raise SbomError("pom.xml が複数あり groupId を決められない: " + name)
    if own:
        group = own[0][0]
        if artifact in groups:
            raise SbomError("maven-groups.txt の行は要らない（JAR の中に pom.xml がある）: " + artifact)
    elif artifact in groups:
        group = groups[artifact]
        used_groups.add(artifact)
    else:
        raise SbomError("groupId が分からない library（maven-groups.txt に足す）: " + artifact)

    # (entry, 文, その library 自身の license の file か, 固定の文の有無に数えるか)。別の物の license の file は、全文として写すだけ
    texts = []
    for entry in entries:
        if entry.endswith((".class", "/")):
            continue
        if LICENSE_FILE.match(entry):
            texts.append((entry, decode(inner.read(entry)), "notice" not in entry.lower(), True))
        elif OTHER_LICENSE_FILE.match(entry):
            texts.append((entry, decode(inner.read(entry)), False, False))
    licenses, source, declared = [], None, []
    if own:
        licenses, _, declared = pom_license(inner, poms[own[0]])
        source = "pom.xml" if licenses else None
    coordinate = "%s:%s:%s" % (group, artifact, version)
    if coordinate in libraries_table:
        if licenses:
            raise SbomError("maven-licenses.json の行は要らない（JAR の中の pom.xml に license がある）: " + coordinate)
        used_poms.add(coordinate)
        licenses, declared = libraries_table[coordinate]["licenses"], libraries_table[coordinate]["declared"]
        source = "Maven の repository の pom（%s）" % libraries_table[coordinate]["declaredIn"]
    if not licenses and "META-INF/MANIFEST.MF" in entries:
        manifest = re.sub(r"\n ", "", decode(inner.read("META-INF/MANIFEST.MF")))
        licenses, declared = from_manifest(manifest)
        source = "MANIFEST の Bundle-License" if licenses else None
    hints = []
    if not licenses:
        for entry, text, is_own, _ in texts:
            if is_own:
                licenses = from_text(text)
                if licenses:
                    source = entry
                    # 文から NOASSERTION になるのは、版か「or later」の分からない GNU の物だけ。source の入手先の要否では GNU の物と数える
                    hints = ["GPL（%s の文。版が分からない）" % entry] if licenses == [NOASSERTION] else []
                    break
    if not licenses:
        licenses, source = [NOASSERTION], None
    owner = ("%s:%s" % (group, artifact), version)
    declared_licenses = list(licenses)
    licenses, election, declared_text = chosen_license(tables, collected, owner[0], version, licenses, declared)
    for entry, text, is_own, fixed in texts:
        if text.strip():
            # 自分の license の file も、宣言の license（人が選ぶ前の物）のどれかの文と読める時だけ全文に数える（名前と URL だけの file は
            # 表示として写すだけ）。全文の決まった license は、別に included_fixed_texts が数える
            counted = is_own and any(reads_as(text, name) for name in declared_licenses if name != NOASSERTION)
            collected.text(owner, entry, text, counted, fixed)
    tables.attach_texts(coordinate, owner, licenses, collected)
    sources = tables.source_of(coordinate, owner, licenses, collected, declared=[] if election else list(declared) + hints)
    collected.row("library", owner[0], version, licenses,
                  elected_source(source, election, declared if any(declared) else declared_licenses) if election else source)
    component = maven_component(group, artifact, version, licenses, source, name, sha256(data), declared=declared_text,
                                elected=election_note(election) if election else None, sources=sources)
    nested = []
    for (inner_group, inner_artifact), path in sorted(poms.items()):
        if (inner_group, inner_artifact) in own:
            continue
        found, inner_version, inner_declared = pom_license(inner, path)
        properties = path.replace("pom.xml", "pom.properties")
        if properties in entries:
            match = re.search(r"^version=(.+)$", decode(inner.read(properties)), re.MULTILINE)
            inner_version = match.group(1).strip() if match else inner_version
        inner_version = inner_version or NOASSERTION
        inner_name = "%s:%s" % (inner_group, inner_artifact)
        inner_source, inherited = "%s に含まれる" % file_name, None
        # license を書かない含まれる pom は、maven-licenses.json の nested の行（含める JAR と根拠を書き、試験が照らす）に書かれた物だけを
        # 使う。groupId や版が JAR と同じでも、行が無ければ NOASSERTION のまま（同じ groupId・版で license の違う module がある）
        key = (coordinate, "%s:%s" % (inner_name, inner_version))
        if key in nested_table:
            if found:
                raise SbomError("maven-licenses.json の nested の行は要らない（含まれる pom.xml に license がある）: %s（%s に含まれる）" % (key[1], key[0]))
            used_poms.add(key)
            row = nested_table[key]
            found, inner_declared = list(row["licenses"]), list(row["declared"])
            evidence = ("%s の pom" if row["evidence"] == "pom" else "%s の MANIFEST の Bundle-License") % row["declaredIn"]
            inherited = "%s（含まれる pom.xml には license が無い）" % evidence
            inner_source = "%s に含まれる（license は %s）" % (file_name, evidence)
            # JAR の中の全文は、license が JAR の宣言（人が選ぶ前の物）と同じ組の時だけ、含まれる物の全文にも数える
            if owner in collected.own_text and set(found) == set(declared_licenses):
                collected.own_text.add((inner_name, inner_version))
                collected.own_bodies.setdefault((inner_name, inner_version), []).extend(collected.own_bodies.get(owner, []))
        found = found or [NOASSERTION]
        inner_licenses = list(found)
        found, election, declared_text = chosen_license(tables, collected, inner_name, inner_version, found, inner_declared)
        inner_coordinate = "%s:%s" % (inner_name, inner_version)
        tables.attach_texts(inner_coordinate, (inner_name, inner_version), found, collected)
        inner_sources = tables.source_of(inner_coordinate, (inner_name, inner_version), found, collected,
                                         declared=[] if election else list(inner_declared))
        collected.row("library", inner_name, inner_version, found,
                      elected_source(inner_source, election, inner_declared if any(inner_declared) else inner_licenses) if election else inner_source)
        nested.append(maven_component(inner_group, inner_artifact, inner_version, found, inherited or "pom.xml", name + "!/" + path,
                                      reference="pkg:maven/%s/%s@%s#in:%s" % (inner_group, inner_artifact, inner_version, file_name),
                                      declared=declared_text, elected=election_note(election) if election else None, sources=inner_sources))
    if nested:
        component["components"] = nested
    return component


def bundled_components(jar, table, collected, tables=None):
    """同梱の frontend・font・data。表と JAR の中身が、過不足なく、中身（SHA-256）まで一致しなければ失敗する。"""
    tables = LicenseTables() if tables is None else tables
    prefix = "BOOT-INF/classes/"
    actual = {}
    for name in jar.namelist():
        path = name[len(prefix):]
        if name.startswith(prefix) and not name.endswith("/") and path.startswith(tuple(table["watched"])):
            actual[path] = sha256(jar.read(name))
    listed, components = {}, []
    for item in table["components"]:
        if not item["files"]:
            raise SbomError("file の無い項目: " + item["name"])
        for path, digest in item["files"].items():
            if path in listed:
                raise SbomError("表に 2 回書かれた file: " + path)
            listed[path] = digest
        owner = (item["name"], item["version"])
        component = bundled_component(item, "asset:" + item["name"], collected, tables)
        # CycloneDX の hashes は 1 つの物の hash。複数の file から成る物は、file ごとの SHA-256 を property（ses:file）だけで持つ
        if len(item["files"]) == 1:
            component["hashes"] = [{"alg": "SHA-256", "content": digest} for digest in item["files"].values()]
        component["properties"] += [{"name": "ses:file", "value": "%s sha256:%s" % pair} for pair in item["files"].items()]
        component["components"] = [bundled_component(part, "asset:%s#%s" % (item["name"], part["name"]), collected, tables, owner[0])
                                   for part in item.get("bundled", [])]
        if not component["components"]:
            del component["components"]
        components.append(component)
    problems = (["表に無い: " + path for path in sorted(set(actual) - set(listed))]
                + ["JAR に無い: " + path for path in sorted(set(listed) - set(actual))]
                + ["中身が違う: " + path for path in sorted(set(actual) & set(listed)) if actual[path] != listed[path]])
    if problems:
        raise SbomError("同梱の file が bundled-components.json と違う: " + "、".join(problems))
    return components


def bundled_component(item, reference, collected, tables, container=None):
    licenses, election = tables.elect("同梱の file", item["name"], item["version"], item["license"], collected)
    component = {"type": item.get("type", "library"), "bom-ref": reference, "name": item["name"], "version": item["version"],
                 "licenses": license_entries(licenses)}
    if item.get("copyright"):
        component["copyright"] = item["copyright"]
    if item.get("purl"):
        component["purl"] = item["purl"]
    component["properties"] = property_list(license_source=item["licenseSource"], note=item.get("note"),
                                            license_declared="; ".join(item["license"]) if election else None,
                                            license_elected=election_note(election) if election else None)
    owner = (item["name"], item["version"])
    paths = item.get("licenseText")
    paths = [] if paths is None else [paths] if isinstance(paths, str) else paths
    if not isinstance(paths, list) or (item.get("licenseText") is not None and not paths) or len(set(map(str, paths))) != len(paths):
        raise SbomError("licenseText は、file の path 1 つか、重ならない path の配列: %s" % item["name"])
    for path in paths:
        # 全文は JAR の licenses/ の下の物を読む（一覧の文と、製品の JAR に入る文を同じにする）。その物の license の文と読める物だけを全文に
        # 数え、読めない物（名前と link だけの物等）は表示として写すだけにする
        text = tables.read(path, item["name"])
        collected.text(owner, path, text, is_license=any(reads_as(text, name) for name in licenses if name != NOASSERTION))
    # 同梱の物には入手先の欄が無いので、D7 の系統の license の物は入手先の無い物になる（選べる別の license を選ぶか、欄を足す）
    sources = tables.source_of(None, owner, licenses, collected, "同梱の file")
    if sources:
        component["externalReferences"] = source_references(sources)
    source = "%s に含まれる" % container if container else item["licenseSource"]
    collected.row("同梱の file", item["name"], item["version"], licenses, elected_source(source, election, item["license"]) if election else source)
    return component


# ---- image の OS の package

DOC_DIRECTORY = re.compile(r"\Ausr/share/doc/([^/]+)\Z")
DOC_COPYRIGHT = re.compile(r"\Ausr/share/doc/([^/]+)/copyright\Z")


def resolved_link(link, target):
    """image の中の symbolic link の行き先（root からの path）。相対は link の dir から解き、root の外を指す物は None。"""
    joined = target.lstrip("/") if target.startswith("/") else posixpath.join(posixpath.dirname(link), target)
    normalized_path = posixpath.normpath(joined) if joined else ""
    if not normalized_path or normalized_path == "." or normalized_path == ".." or normalized_path.startswith(("../", "/")):
        return None
    return normalized_path


def deb_copyright(contents, links, package, origins=None):
    """dpkg の package の copyright の file。(image の中の path か None, 一覧の出所, 参照された license の名前の list)。
    参照された名前（DEP-5 の License: 欄の値と、/usr/share/common-licenses/<名前> への参照。現れた順で重ならず、文の終わりの「.」を除く）は、
    package の一部の file・文書・packaging にだけ掛かることがあるので、license の判断に使わない（property に参考として残すだけ）。
    doc の dir（Debian policy §12.5 が同じ source の package に許す形）か copyright の file（§12.5 は許さない）が symbolic link の物は、行き先が
    root の中の /usr/share/doc/<別の package>（の copyright）で、origins（dpkg の status の package -> source package の名前）でその package が
    同じ source package と分かる時だけ 1 段辿る。他（root の外・別の形の行き先・別の source・判定できない物）は辿らず、copyright が無いと数える。
    空（空白だけ）の copyright も無いと数える。"""
    origins = origins or {}
    path = "usr/share/doc/%s/copyright" % package
    directory = "usr/share/doc/" + package
    followed, target = None, None
    if path not in contents and directory in links:
        resolved = resolved_link(directory, links[directory])
        if resolved and DOC_DIRECTORY.match(resolved):
            target, followed = resolved + "/copyright", directory
        else:
            return None, None, []
    elif path not in contents and path in links:
        resolved = resolved_link(path, links[path])
        if resolved and DOC_COPYRIGHT.match(resolved):
            target, followed = resolved, path
        else:
            return None, None, []
    if target:
        other = DOC_COPYRIGHT.match(target).group(1)
        if origins.get(package) is None or origins.get(other) != origins.get(package):
            return None, None, []
        path = target
    data = contents.get(path)
    if data is None or not decode(data).strip():
        return None, None, []
    text = decode(data)
    referenced = []
    if text.lstrip().startswith("Format:"):
        referenced += [match.group(1).strip() for match in re.finditer(r"^License:[ \t]*(\S[^\n]*)$", text, re.MULTILINE)]
    referenced += [match.group(1).rstrip(".") for match in COMMON_LICENSE.finditer(text)]
    referenced = [name for index, name in enumerate(referenced) if name and name not in referenced[:index]]
    source = "/" + path + ("（/%s の symbolic link を辿った）" % followed if followed else "")
    return "/" + path, source, referenced


def deb_status(contents):
    """dpkg の status の入れてある package（Package・Version・Architecture と、source package の名前と版）。Source: 欄が無ければ binary と同じ
    名前と版、「<名前> (<版>)」の形なら括弧の中が source の版（dpkg の決まり）。欄があって読めない時は、名前と版を None にする（binary の名前で
    黙って作らない。入手先の無い物になり、symbolic link も辿らない）。"""
    sources = [contents[path] for path in sorted(contents) if path == "var/lib/dpkg/status" or path.startswith("var/lib/dpkg/status.d/")]
    for block in re.split(r"\n\s*\n", "\n\n".join(decode(source) for source in sources)):
        fields = dict(re.findall(r"^([A-Za-z-]+):[ \t]*([^\n]*)$", block, re.MULTILINE))
        if not fields.get("Package") or "installed" not in fields.get("Status", "install ok installed").split():
            continue
        if "Source" in fields:
            origin = re.match(r"\A([a-z0-9][a-z0-9+.-]*)(?:[ \t]+\(([0-9][A-Za-z0-9.+~:-]*)\))?\Z", fields["Source"].strip())
            source_name = origin.group(1) if origin else None
            source_version = (origin.group(2) or fields["Version"]) if origin else None
        else:
            source_name, source_version = fields["Package"], fields["Version"]
        yield fields["Package"], fields["Version"], fields.get("Architecture", "all"), source_name, source_version


def deb_packages(contents, links, release, delegation=None):
    """dpkg の package。delegation（license-allowances.json の delegations の dpkg の行）がある時だけ、copyright の file がある物の license を
    LicenseRef-debian-copyright にする（その file の通りという意味）。copyright が無い物と、決定の無い時は NOASSERTION。source の入手先（D7）は
    license に依らず全ての package に、os-release の ID と source package の名前と版から作る（作れない ID と、Source: 欄を読めない物は None）。"""
    identifier = release.get("ID", "debian")
    distribution = "%s-%s" % (identifier, release.get("VERSION_ID", ""))
    installed = list(deb_status(contents))
    origins = {name: source_name for name, _, _, source_name, _ in installed}
    for name, version, arch, source_name, source_version in installed:
        path, source, referenced = deb_copyright(contents, links, name, origins)
        delegated = bool(path and delegation)
        pattern = DEB_SOURCE.get(identifier)
        yield {
            "name": name, "version": version, "licenses": [DELEGATED["dpkg"]] if delegated else [NOASSERTION], "source": source,
            "referenced": referenced, "delegated": DECISION % delegation["checkedOn"] if delegated else None,
            "purl": "pkg:deb/%s/%s@%s?arch=%s&distro=%s" % (identifier, quote(name, safe=""), quote(version, safe=""), arch, distribution),
            "manager": "dpkg", "origin": "%s %s" % (source_name, source_version) if source_name else None,
            "sources": [pattern % (quote(source_name, safe=""), quote(source_version, safe=":~"))] if pattern and source_name else None,
        }


def apk_packages(contents, release):
    """apk の package。license は installed の L: 欄（無ければ NOASSERTION）。source の入手先（D7）は、license が D7 の系統の物だけに、c: 欄の
    aports の commit から作る（欄が無ければ None）。"""
    distribution = "%s-%s" % (release.get("ID", "alpine"), release.get("VERSION_ID", ""))
    for path in ("lib/apk/db/installed", "usr/lib/apk/db/installed"):
        if path not in contents:
            continue
        for block in re.split(r"\n\s*\n", decode(contents[path])):
            fields = dict(re.findall(r"^([A-Za-z]):([^\n]*)$", block, re.MULTILINE))
            if not fields.get("P"):
                continue
            commit = fields.get("c", "").strip()
            yield {
                "name": fields["P"], "version": fields["V"], "licenses": [fields.get("L") or NOASSERTION],
                "source": "/" + path if fields.get("L") else None, "referenced": [], "delegated": None,
                "purl": "pkg:apk/%s/%s@%s?arch=%s&distro=%s" % (release.get("ID", "alpine"), quote(fields["P"], safe=""), quote(fields["V"], safe=""), fields.get("A", "x86_64"), distribution),
                "manager": "apk", "origin": fields.get("o", "").strip() or None,
                "sources": [APK_SOURCE % commit] if re.match(r"\A[0-9a-f]{40}\Z", commit) else None,
            }


def key_values(data):
    return {key: value.strip('"') for key, value in re.findall(r"^([A-Z_]+)=([^\n]*)$", decode(data), re.MULTILINE)}


def wanted_in_image(path):
    return (path in ("var/lib/dpkg/status", "lib/apk/db/installed", "usr/lib/apk/db/installed", "etc/os-release", "usr/lib/os-release",
                     "opt/java/openjdk/release", JRE_LICENSE)
            or path.startswith("var/lib/dpkg/status.d/")
            or (path.startswith("usr/share/doc/") and path.endswith("/copyright")))


def rds_ca_bundle():
    """app と移行用の image の truststore の元の束。README の表の SHA-256 と一致しなければ失敗する（取得日・取得元も表から読む）。"""
    with open(os.path.join(ROOT, *RDS_CA.split("/")), "rb") as stream:
        data = stream.read()
    with open(os.path.join(ROOT, *RDS_CA_README.split("/")), "rb") as stream:
        readme = decode(stream.read())
    recorded = re.search(r"^\| SHA-256 \| `([0-9a-f]{64})` \|$", readme, re.MULTILINE)
    fetched = re.search(r"^\| 取得日 \| ([0-9]{4}-[0-9]{2}-[0-9]{2}) \|$", readme, re.MULTILINE)
    source = re.search(r"^\| 取得元 \| `(https://[^`]+)` \|$", readme, re.MULTILINE)
    if not (recorded and fetched and source):
        raise SbomError("RDS の証明書の束の README に、SHA-256・取得日・取得元の行が無い")
    if recorded.group(1) != sha256(data):
        raise SbomError("RDS の証明書の束の SHA-256 が README と違う")
    return {"sha256": recorded.group(1), "fetched": fetched.group(1), "source": source.group(1),
            "certificates": data.count(b"-----BEGIN CERTIFICATE-----")}


def rds_ca_component(name, bundle, truststore, collected):
    collected.row("image の証明書の束（%s）" % name, "amazon-rds-ca-global-bundle", bundle["fetched"], [NOASSERTION],
                  "AWS が公開している Amazon RDS の認証局の証明書 %d 枚" % bundle["certificates"])
    return {
        "type": "data", "bom-ref": "rds-ca:" + name, "name": "amazon-rds-ca-global-bundle", "version": bundle["fetched"],
        "supplier": {"name": "Amazon Web Services"}, "hashes": [{"alg": "SHA-256", "content": bundle["sha256"]}],
        "licenses": license_entries([NOASSERTION]), "externalReferences": [{"type": "distribution", "url": bundle["source"]}],
        "properties": property_list(certificates=bundle["certificates"], truststore="/" + TRUSTSTORE, truststore_sha256=truststore),
    }


def jre_sources(java):
    """JRE の source の入手先（D7）。release の file の IMPLEMENTOR が JRE_SOURCE にあり、JAVA_RUNTIME_VERSION が「<版>+<build>」（末尾の
    -LTS 等は除く）の時だけ作る。作れなければ None（入手先の無い物になる）。"""
    patterns = JRE_SOURCE.get(java.get("IMPLEMENTOR", ""))
    match = re.match(r"\A(([0-9]+)(?:\.[0-9]+)*\+[0-9]+)(?:-[A-Za-z0-9.]+)?\Z", java.get("JAVA_RUNTIME_VERSION", ""))
    if not patterns or not match:
        return None
    values = {"feature": match.group(2), "tag": quote(match.group(1), safe=""), "plain": match.group(1)}
    return [pattern % values for pattern in patterns]


def signature_name(path):
    """名前が ClamAV のウイルスの定義（署名）の file の物か。大文字と小文字を区別せず、圧縮・固めた形の拡張子を外した内側の拡張子も見る。"""
    lowered = path.lower()
    under_clamav = "clamav" in lowered.split("/")[:-1]
    name = lowered.rpartition("/")[2]
    while name:
        if name.endswith(SIGNATURE_CONTAINERS) or (under_clamav and name.endswith(SIGNATURE_FILES)):
            return True
        wrapper = next((suffix for suffix in SIGNATURE_WRAPPERS if name.endswith(suffix) and len(name) > len(suffix)), None)
        if wrapper is None:
            return False
        name = name[:-len(wrapper)]
    return False


def unwrapped_head(head):
    """gzip・xz・bzip2 で圧縮した file の先頭の、展開した後の先頭（読めなければ b""）。"""
    try:
        if head[:2] == GZIP_MAGIC:
            return zlib.decompressobj(16 + zlib.MAX_WBITS).decompress(head, 1024)
        if head[:6] == XZ_MAGIC:
            return lzma.LZMADecompressor().decompress(head, 1024)
        if head[:3] == b"BZh":
            return bz2.BZ2Decompressor().decompress(head, 1024)
    except (zlib.error, lzma.LZMAError, OSError, EOFError, ValueError):
        return b""
    return b""


def signature_head(head):
    """file の先頭が、ClamAV の CVD・CLD・CUD の header か（gzip・xz・bzip2 の中と、tar の最初の file の名前と先頭も見る）。"""
    for data in (head, unwrapped_head(head)):
        if data.startswith(SIGNATURE_HEADER):
            return True
        if len(data) >= 512 and data[257:262] == b"ustar":
            if signature_name(data[:100].split(NUL)[0].decode("latin-1")) or data[512:].startswith(SIGNATURE_HEADER):
                return True
    return False


def signature_files(paths, heads=None):
    """image の中の ClamAV のウイルスの定義（署名）の file（/ で始まる path）。名前（signature_name）か先頭（signature_head。heads は
    path -> 先頭の byte 列の list）で数える。paths と heads は、後の層で消した物も含む全ての層の物を渡す（消しても一式に入る）。"""
    found = {path for path in paths if signature_name(path)}
    found.update(path for path, blocks in (heads or {}).items() if any(signature_head(block) for block in blocks))
    return ["/" + path for path in sorted(found)]


def clamav_component(layout, paths, collected, table):
    """ClamAV 本体（公式の image は source から作って置くため、OS の package の一覧には出ない）。版は base の tag から取る。license は
    image-licenses.json の行（同じ版の上流の tag の COPYING.txt と COPYING/ の下の文）の全てで、選ぶ物ではない（AND の expression）。UnRAR の
    license は image に libclamunrar がある時だけ入れ、有無を一覧の出所と SBOM の property に書く。表の版が base の版と違えば失敗する。版の
    分からない base は NOASSERTION と書き、入手先の無い物にする（正式の版を止める）。"""
    base = layout.labels.get("org.opencontainers.image.base.name", "")
    match = re.search(r"clamav:([0-9][0-9.]*)", base)
    clamav_version = match.group(1) if match else NOASSERTION
    # 後の層で消した library も下の層の blob として一式に入るので、全ての層の名前で見る
    unrar = sorted("/" + path for path in layout.layer_paths if UNRAR_LIBRARY.search(path))
    hidden = [path for path in unrar if path[1:] not in paths]
    unrar_note = "image に無い（UnRAR の license は含めない）"
    if unrar:
        unrar_note = "image にある（%s）" % "、".join(unrar)
        if hidden:
            unrar_note += "。うち %s は、後の層で消されているが、下の層に含まれる" % "、".join(hidden)
    kind = "image の application（clamav）"
    owner = ("clamav", clamav_version)
    collected.managers.add("clamav")
    texts = []
    if clamav_version == NOASSERTION:
        licenses, source = [NOASSERTION], "base の image（%s）" % (base or NOASSERTION)
    else:
        if table is None or table["version"] != clamav_version:
            raise SbomError("ClamAV の版（base の image の %s）が、license の表（image-licenses.json）の版（%s）と違う（版を上げた時は、その版の"
                            "上流の tag の COPYING.txt と COPYING/ の文を取り直して表を直す）" % (clamav_version, table["version"] if table else "無し"))
        # 本体の license（COPYING.txt）を先に、他は表の順に並べる。UnRAR の行は library がある時だけ
        texts = sorted((row for row in table["texts"] if not row.get("onlyWith") or unrar), key=lambda row: row["file"] != "COPYING.txt")
        licenses = []
        for row in texts:
            if row["license"] not in licenses:
                licenses.append(row["license"])
        source = ("base の image（%s）。license は ClamAV %s の公式の source の COPYING.txt と COPYING/ の文（2 節）。UnRAR の部品"
                  "（libclamunrar）は %s。組み込まれた Rust の部品（crate）は [%s] の行" % (base, clamav_version, unrar_note, CRATE_KIND))
        if table.get("rustStandardLibrary") is not None:
            source += "、組み込まれた Rust の標準 library は [%s] の行" % RUST_STD_KIND
    crates = table.get("crates") if clamav_version != NOASSERTION else None
    rust_std = table.get("rustStandardLibrary") if clamav_version != NOASSERTION else None
    collected.clamav = {"licensed": clamav_version != NOASSERTION, "unrar": unrar,
                        "crates": len(crates) if crates is not None else None,
                        "rustStandardLibrary": rust_std["license"] if rust_std is not None else None}
    collected.row(kind, "clamav", clamav_version, licenses, source)
    # 全文は一覧の 2 節に写す。library・同梱の物の固定の文（FIXED_TEXT）の有無には数えない（image の有無で library の不足が変わらない）
    for row in texts:
        collected.text(owner, "%s（%s）" % (row["file"], row["source"]), row["body"], fixed=False)
    # ClamAV 本体は license の判断に依らず source の入手先を書く（D7）。release の tarball は、組み込まれた crate の source も含む
    urls = collected.source(kind, owner, licenses, [CLAMAV_SOURCE % clamav_version, CLAMAV_TARBALL % (clamav_version, clamav_version)]
                            if clamav_version != NOASSERTION else None)
    component = {"type": "application", "bom-ref": "clamav", "name": "clamav", "version": clamav_version,
                 "licenses": [{"expression": " AND ".join(licenses)}] if len(licenses) > 1 else license_entries(licenses)}
    if urls:
        component["externalReferences"] = source_references(urls)
    component["properties"] = property_list(
        license_source="ClamAV %s の公式の source の COPYING.txt と COPYING/" % clamav_version if texts else None,
        unrar=unrar_note, signatures="含めていない（ClamAV が起動の時に、配布元か社内の mirror・proxy から取る）",
        rust_crates=("%d 件（この component の components）" % len(crates)) if crates is not None else (
            "表が無い（license の分からない物）" if clamav_version != NOASSERTION else None),
        rust_standard_library="この component の components（版の番号は記録されていない）" if rust_std is not None else None)
    if clamav_version != NOASSERTION:
        component["components"] = clamav_crates(clamav_version, crates, collected)
        if rust_std is not None:
            component["components"] += rust_standard_library(clamav_version, rust_std, collected)
    return component


CRATE_KIND = "image の application（clamav）に組み込まれた Rust の部品（crate）"
RUST_STD_KIND = "image の application（clamav）に組み込まれた Rust の標準 library"


def rust_standard_library(version, library, collected):
    """libclamav に組み込まれた Rust の標準 library（image-licenses.json の clamav.rustStandardLibrary）の一覧の行と、SBOM の component（clamav
    の component の下に入れる）。版は記録が無いため番号を書かず、一覧には「ClamAV <版> の build に使われた版」と書き、component には version を
    書かない（推測しない）。license は組み込まれる物の全体の式（RUST_STD_LICENSE。理由も書く）、全文は既に一式にある文（2 節の同じ文に、
    この行の名前を足す）。
    license が D7 の系統の物になった時は、版の分からない物の入手先を作れないので、入手先の無い物にする（正式の版を止める）。"""
    owner = (RUST_STD_NAME, RUST_STD_VERSION % version)
    collected.row(RUST_STD_KIND, owner[0], owner[1], [library["license"]],
                  "%s。ClamAV の build に使われた Rust の toolchain から組み込まれ、ClamAV の source の部品の一覧（Cargo.lock）には載らない。"
                  "版の番号は記録されていないため書いていない。著作権者: %s" % (RUST_STD_LICENSE_REASON, library["copyright"]))
    for text in library["texts"]:
        collected.text(owner, "「%s」のうち %s の文。著作権者: %s" % (library["license"], "・".join(text["licenses"]), library["copyright"]),
                       text["body"], fixed=False)
    if needs_source([library["license"]]):
        collected.source(RUST_STD_KIND, owner, [library["license"]], None)
    tree = parse_license_expression(library["license"])
    return [{"type": "library", "bom-ref": "clamav-rust-standard-library", "name": RUST_STD_NAME,
             "description": "ClamAV %s の build に使われた Rust の標準 library。版の番号は記録されていないため書いていない" % version,
             "licenses": [{"license": {"id": tree[1]}}] if tree[0] == "id" else [{"expression": library["license"]}],
             "copyright": library["copyright"],
             "properties": property_list(license_source="%s（全文は一覧の 2 節）" % RUST_STD_LICENSE_REASON,
                                         version="記録されていない（%s）" % owner[1])}]


def clamav_crates(version, crates, collected):
    """ClamAV の libclamav に組み込まれた Rust の部品（crate）の一覧の行と、SBOM の component（clamav の component の下に入れる）。license は
    crate の Cargo.toml の SPDX の式（OR は選べる、AND は全てに従う）、全文は crate の vendor の文か SPDX の標準の文。license が D7 の系統の
    物（MPL-2.0 等）は、crate の source（crates.io か GitHub の commit）と ClamAV の release の tarball を入手先に書く。表（image-licenses.json
    の clamav.crates）が無ければ、license の分からない物と入手先の無い物を 1 行ずつ足す（正式の版を止める。試しは報告だけ）。"""
    tarball = CLAMAV_TARBALL % (version, version)
    if crates is None:
        owner = ("clamav-rust-crates", version)
        source = "ClamAV %s の Rust の部品（crate）の license の表が無い" % version
        collected.row(CRATE_KIND, owner[0], version, [NOASSERTION], source)
        collected.source(CRATE_KIND, owner, [NOASSERTION], None)
        return [{"type": "library", "bom-ref": "clamav-crate:unknown", "name": owner[0], "version": version, "licenses": license_entries([NOASSERTION]),
                 "properties": property_list(license_source=source)}]
    components = []
    for row in crates:
        owner = (row["name"], row["version"])
        declared = "（Cargo.toml の宣言は「%s」。「/」は OR と読んだ）" % row["declared"] if row.get("declared") else ""
        place = "ClamAV %s の公式の source の .cargo/vendor/%s" % (version, row["vendor"])
        collected.row(CRATE_KIND, row["name"], row["version"], [row["license"]], "%s/Cargo.toml%s" % (place, declared))
        for text in row["texts"]:
            if text["file"] is None:
                label = ("SPDX の標準の文（%s。crate に、この license の文が無いため補った）。著作者（crate の Cargo.toml の authors）: %s"
                         % (text["licenses"][0], text["holders"] or "書かれていない"))
            else:
                label = "%s/%s" % (place, text["file"])
            collected.text(owner, label, text["body"], fixed=False)
        urls = None
        if needs_source([row["license"]]):
            urls = collected.source(CRATE_KIND, owner, [row["license"]], [row["source"], tarball])
        tree = parse_license_expression(row["license"])
        component = {"type": "library", "bom-ref": "clamav-crate:%s@%s" % owner, "name": row["name"], "version": row["version"],
                     "licenses": [{"license": {"id": tree[1]}}] if tree[0] == "id" else [{"expression": row["license"]}]}
        if row["source"] == CRATE_REGISTRY_SOURCE % (row["name"], row["name"], row["version"]):
            component["purl"] = "pkg:cargo/%s@%s" % owner
        if urls:
            component["externalReferences"] = source_references(urls)
        component["properties"] = property_list(license_source="%s（Cargo.toml と license の文）" % place, license_declared=row.get("declared"),
                                                crate_source=row["source"])
        components.append(component)
    return components


def image_sbom(name, layout, version, commit, timestamp, jar_digest, collected, bundle, delegations=None, image_licenses=None):
    layout.verify_layers()
    heads = {} if name == "clamav" else None
    contents, hashes, paths, links = layout.read_files(
        wanted_in_image, lambda path: (path.startswith("app/") and path.endswith(".jar")) or path == TRUSTSTORE, heads=heads)
    placeholder = layout.labels.get("ses.placeholder") == "true"
    if name == "clamav":
        # ウイルスの定義（署名）は配布物に含めない。試しでも正式でも、本物でない印の image でも止める。後の層で消した物も下の層の blob として
        # 一式に入るので、全ての層の名前と先頭で見る
        found = signature_files(layout.layer_paths, heads)
        if found:
            raise SbomError("ClamAV の image にウイルスの定義（署名）の file がある（署名は配布物に含めず、起動の時に取る。base は署名を含まない"
                            " _base の tag にする）: %s" % ("、".join(found[:10]) + ("、…" if len(found) > 10 else "")))
    release = key_values(contents.get("etc/os-release") or contents.get("usr/lib/os-release") or b"")
    packages = list(deb_packages(contents, links, release, (delegations or {}).get("dpkg"))) + list(apk_packages(contents, release))
    if not packages and not placeholder:
        raise SbomError("image の OS の package を読めない: " + name)
    components = []
    if release.get("ID"):
        components.append({"type": "operating-system", "bom-ref": "os:" + name, "name": release["ID"], "version": release.get("VERSION_ID", NOASSERTION)})
    kind = "image の OS の package（%s）" % name
    system = release.get("NAME") or OS_NAMES.get(release.get("ID", ""), release.get("ID") or "Linux")
    for package in sorted(packages, key=lambda item: (item["name"], item["version"])):
        collected.managers.add(package["manager"])
        collected.systems.setdefault(package["manager"], set()).add(system)
        collected.row(kind, package["name"], package["version"], package["licenses"], package["source"])
        # source の入手先（D7）: dpkg の package は license に依らず全て、apk の package は license が D7 の系統の物だけ
        urls = None
        if package["manager"] == "dpkg" or needs_source(package["licenses"]):
            urls = collected.source(kind, (package["name"], package["version"]), package["licenses"], package["sources"])
        component = {
            "type": "library", "bom-ref": package["purl"], "name": package["name"], "version": package["version"],
            "licenses": license_entries(package["licenses"]), "purl": package["purl"],
        }
        if urls:
            component["externalReferences"] = source_references(urls)
        component["properties"] = property_list(license_source=package["source"], license_referenced="; ".join(package["referenced"]) or None,
                                                license_delegated=package["delegated"], source_package=package["origin"])
        components.append(component)
    if "opt/java/openjdk/release" in contents:
        java = key_values(contents["opt/java/openjdk/release"])
        text = re.sub(r"\s+", " ", decode(contents.get(JRE_LICENSE, b""))).lower()
        known = "gnu general public license" in text and "version 2, june 1991" in text and '"classpath" exception to the gpl' in text
        licenses = ["GPL-2.0-only WITH Classpath-exception-2.0"] if known else [NOASSERTION]
        source = "/" + JRE_LICENSE if known else None
        kind = "image の JRE（%s）" % name
        collected.managers.add("jre")
        collected.row(kind, "openjdk-jre", java.get("JAVA_VERSION", NOASSERTION), licenses, source)
        urls = collected.source(kind, ("openjdk-jre", java.get("JAVA_VERSION", NOASSERTION)), licenses, jre_sources(java))
        component = {
            "type": "platform", "bom-ref": "jre:" + name, "name": "openjdk-jre", "version": java.get("JAVA_VERSION", NOASSERTION),
            "supplier": {"name": java.get("IMPLEMENTOR", NOASSERTION)}, "licenses": license_entries(licenses),
        }
        if urls:
            component["externalReferences"] = source_references(urls)
        component["properties"] = property_list(license_source=source, runtime_version=java.get("JAVA_RUNTIME_VERSION"))
        components.append(component)
    if name == "clamav" and not placeholder:
        components.append(clamav_component(layout, paths, collected, (image_licenses or {}).get("clamav")))
    jars = {path: digest for path, digest in hashes.items() if path.endswith(".jar")}
    if name in ("app", "migrator"):
        if jars != {"app/app.jar": jar_digest}:
            raise SbomError("image %s の JAR が、検査した release の JAR と違う: %s" % (name, sorted(jars)))
        if TRUSTSTORE not in hashes:
            raise SbomError("image %s に RDS の証明書の truststore（/%s）が無い" % (name, TRUSTSTORE))
        components.append(rds_ca_component(name, bundle, hashes[TRUSTSTORE], collected))
        components.append({
            "type": "application", "bom-ref": "application", "name": "ses-manager-pro", "version": version,
            "hashes": [{"alg": "SHA-256", "content": jar_digest}], "properties": property_list(file="app/app.jar", sbom="application.cdx.json"),
        })
    return document(version, timestamp, {
        "type": "container", "bom-ref": "image:" + name, "name": "ses-manager-pro/" + name, "version": version,
        "hashes": [{"alg": "SHA-256", "content": layout.digest[len("sha256:"):]}],
        "properties": property_list(commit=commit, digest=layout.digest),
    }, components)


# ---- 出力

def document(version, timestamp, subject, components):
    body = {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "version": 1,
        "metadata": {
            "timestamp": timestamp,
            "tools": {"components": [{"type": "application", "name": "generate_sbom.py", "version": version}]},
            "component": subject,
        },
        "components": components,
    }
    references = []

    def collect(items):
        for item in items:
            references.append(item["bom-ref"])
            collect(item.get("components", []))

    collect([subject] + components)
    duplicated = sorted({reference for reference in references if references.count(reference) > 1})
    if duplicated:
        raise SbomError("bom-ref が重なる: " + "、".join(duplicated))
    # 同じ入力から同じ SBOM になるように、番号は中身から作る
    body["serialNumber"] = "urn:uuid:" + str(uuid.uuid5(uuid.NAMESPACE_URL, json.dumps(body, sort_keys=True, ensure_ascii=False)))
    return body


def gaps(collected):
    included = collected.included_fixed_texts()
    unknown, missing = [], []
    for kind, name, version, licenses, source in collected.rows:
        if NOASSERTION in licenses:
            unknown.append({"kind": kind, "name": name, "version": version, "source": source})
        if kind not in ("library", "同梱の file"):
            continue
        # 自分の license の file があれば足りるとする。ただし人が選んだ license は、選ばなかった方の文や「どちらか」を書くだけの file では
        # 足りない。全文の決まった物ならその全文（下の included）、他は自分の文が選んだ license と読めることを求める
        if (name, version) in collected.own_text:
            if (kind, name, version) not in collected.elected:
                continue
            chosen = licenses[0]
            if text_family(chosen) not in FIXED_TEXT and any(reads_as(body, chosen) for body in collected.own_bodies.get((name, version), [])):
                continue
        # 複数の license が書かれた物は、どれか1つの全文があればよいとは限らないので、無い物を全て挙げる
        lacking = [license_name for license_name in licenses if license_name != NOASSERTION and text_family(license_name) not in included]
        if lacking or licenses == (NOASSERTION,):
            missing.append({"kind": kind, "name": name, "version": version, "license": list(licenses), "lacking": lacking, "source": source})
    return {"unknownLicense": unknown, "missingText": missing, "missingSource": list(collected.missing_sources)}


ALLOWANCE_FIELDS = ("gap", "kind", "name", "version", "reason", "checkedBy", "checkedOn")


def read_allowances(path):
    """人が確かめて許した不足の表（license-allowances.json）。形が違えば、試しでも失敗する。"""
    with open(path, encoding="utf-8") as stream:
        table = json.load(stream)
    items = table.get("allowances") if isinstance(table, dict) else None
    if not isinstance(items, list):
        raise SbomError("license-allowances.json に allowances の配列が無い")
    seen = set()
    for item in items:
        if not isinstance(item, dict) or sorted(item) != sorted(ALLOWANCE_FIELDS):
            raise SbomError("license-allowances.json の行の項目が違う（%s）: %r" % ("・".join(ALLOWANCE_FIELDS), item))
        if any(not isinstance(item[field], str) or not item[field].strip() for field in ALLOWANCE_FIELDS):
            raise SbomError("license-allowances.json の行に空の項目がある: %r" % (item,))
        if item["gap"] not in ("unknownLicense", "missingText"):
            raise SbomError("license-allowances.json の gap は unknownLicense か missingText: %r" % (item,))
        if not re.match(r"\A20[0-9]{2}-[01][0-9]-[0-3][0-9]\Z", item["checkedOn"]):
            raise SbomError("license-allowances.json の checkedOn は YYYY-MM-DD: %r" % (item,))
        key = (item["gap"], item["kind"], item["name"], item["version"])
        if key in seen:
            raise SbomError("license-allowances.json に同じ行が 2 つある: %r" % (item,))
        seen.add(key)
    return items


DELEGATION_FIELDS = ("manager", "license", "reason", "checkedBy", "checkedOn")


def read_delegations(path):
    """license-allowances.json の delegations（image の OS の package の license を、image の中の各 package の copyright の file に委ねると
    いう利用者の決定）。manager -> 行。今は dpkg だけで、license は LicenseRef-debian-copyright。行が無ければ、dpkg の package は NOASSERTION
    のまま。形が違えば、試しでも失敗する。"""
    with open(path, encoding="utf-8") as stream:
        table = json.load(stream)
    items = table.get("delegations", []) if isinstance(table, dict) else None
    if not isinstance(items, list):
        raise SbomError("license-allowances.json の delegations は配列")
    delegations = {}
    for item in items:
        if not isinstance(item, dict) or sorted(item) != sorted(DELEGATION_FIELDS):
            raise SbomError("license-allowances.json の delegations の行の項目が違う（%s）: %r" % ("・".join(DELEGATION_FIELDS), item))
        if any(not isinstance(item[field], str) or not item[field].strip() for field in DELEGATION_FIELDS):
            raise SbomError("license-allowances.json の delegations の行に空の項目がある: %r" % (item,))
        if DELEGATED.get(item["manager"]) != item["license"]:
            raise SbomError("license-allowances.json の delegations の manager と license は %s: %r"
                            % ("・".join("%s と %s" % pair for pair in sorted(DELEGATED.items())), item))
        if not re.match(r"\A20[0-9]{2}-[01][0-9]-[0-3][0-9]\Z", item["checkedOn"]):
            raise SbomError("license-allowances.json の delegations の checkedOn は YYYY-MM-DD: %r" % (item,))
        if item["manager"] in delegations:
            raise SbomError("license-allowances.json の delegations に同じ manager の行が 2 つある: %r" % (item,))
        delegations[item["manager"]] = item
    return delegations


ELECTION_FIELDS = ("kind", "name", "version", "declared", "chosen", "reason", "checkedBy", "checkedOn")
ELECTION_KINDS = ("library", "同梱の file")


def read_elections(path):
    """license-allowances.json の elections（選べる複数の license が宣言された物で、人が選んだ 1 つ）。(分類, 名前, 版) -> 行。
    declared は今の宣言の license の組（SBOM の一覧と同じ書き方・順。読めない物は NOASSERTION）、chosen はその中の SPDX の id 1 つ。
    形が違えば、試しでも失敗する。"""
    with open(path, encoding="utf-8") as stream:
        table = json.load(stream)
    items = table.get("elections", []) if isinstance(table, dict) else None
    if not isinstance(items, list):
        raise SbomError("license-allowances.json の elections は配列")
    elections = {}
    for item in items:
        if not isinstance(item, dict) or sorted(item) != sorted(ELECTION_FIELDS):
            raise SbomError("license-allowances.json の elections の行の項目が違う（%s）: %r" % ("・".join(ELECTION_FIELDS), item))
        if any(not isinstance(item[field], str) or not item[field].strip() for field in ELECTION_FIELDS if field != "declared"):
            raise SbomError("license-allowances.json の elections の行に空の項目がある: %r" % (item,))
        declared = item["declared"]
        if (not isinstance(declared, list) or len(declared) < 2 or len(set(map(str, declared))) != len(declared)
                or any(not isinstance(name, str) or not name.strip() for name in declared)):
            raise SbomError("license-allowances.json の elections の declared は、2 つ以上の重ならない license の配列: %r" % (item,))
        if item["kind"] not in ELECTION_KINDS:
            raise SbomError("license-allowances.json の elections の kind は %s のどれか: %r" % ("・".join(ELECTION_KINDS), item))
        if item["chosen"] == NOASSERTION or item["chosen"] not in declared or not spdx_expression(item["chosen"]):
            raise SbomError("license-allowances.json の elections の chosen は、declared の中の SPDX の id: %r" % (item,))
        if not re.match(r"\A20[0-9]{2}-[01][0-9]-[0-3][0-9]\Z", item["checkedOn"]):
            raise SbomError("license-allowances.json の elections の checkedOn は YYYY-MM-DD: %r" % (item,))
        key = (item["kind"], item["name"], item["version"])
        if key in elections:
            raise SbomError("license-allowances.json の elections に同じ物の行が 2 つある: %r" % (item,))
        elections[key] = item
    return elections


def blocking(gap, allowances):
    """正式の納品物を止める不足（license の分からない物と、全文が要る license で全文の無い物と、source の入手先が要るのに無い物）から、
    許した物を除く（入手先の無い物は、許可の表の gap に書けないので、許せない）。(止める物, 何にも当たらない許可の行) を返す。"""
    found = [("unknownLicense", item) for item in gap["unknownLicense"]]
    found += [("missingText", item) for item in gap["missingText"]
              if item["license"] == [NOASSERTION] or any(text_family(name) not in TEXT_NOT_REQUIRED for name in item["lacking"])]
    found += [("missingSource", item) for item in gap.get("missingSource", [])]
    keys = {(item["gap"], item["kind"], item["name"], item["version"]) for item in allowances}
    remaining = [dict(item, gap=kind) for kind, item in found if (kind, item["kind"], item["name"], item["version"]) not in keys]
    used = {(kind, item["kind"], item["name"], item["version"]) for kind, item in found}
    stale = [item for item in allowances if (item["gap"], item["kind"], item["name"], item["version"]) not in used]
    return remaining, stale


def os_label(collected, manager):
    """一覧に書く実行環境の OS の名前（例「Ubuntu」）。"""
    return "・".join(sorted(collected.systems.get(manager, ()))) or OS_NAMES[{"dpkg": "debian", "apk": "alpine"}[manager]]


def unsafe_characters(value):
    """申し出の値に入れない文字（UNSAFE_CATEGORIES）の「U+XXXX」の list。"""
    return ["U+%04X" % ord(character) for character in value if unicodedata.category(character) in UNSAFE_CATEGORIES]


def source_offer(provider, address, trial):
    """一覧の 4 節の申し出に書く (提供元の会社名, 宛先の行の list, 置き換えた物の list)（利用者の決定 D8）。値は repo に書かず、release の
    workflow が repository の Actions variables（SOURCE_OFFER_PROVIDER・SOURCE_OFFER_ADDRESS）から渡す。前後の空白を除き、正式の版は 2 つとも
    要る（無ければ止まる）。試しは、無い物を置き換えの文にする。会社名は 1 行、宛先（住所・部署・会社の連絡用の mail address 等）は改行（LF か
    CRLF）で分けた複数の行でもよい。どちらも、C0・C1 の制御文字、双方向の制御文字等の書式の文字、行と段落の区切りを含まない
    （UNSAFE_CATEGORIES）。assemble_delivery.py の preflight も、正式の版ならこれで確かめる。"""
    provider = (provider or "").strip()
    lines = [line.strip() for line in re.split(r"\r?\n", address or "") if line.strip()]
    unsafe = unsafe_characters(provider) + [code for line in lines for code in unsafe_characters(line)]
    if unsafe:
        raise SbomError("--source-offer-provider（提供元の会社名）は 1 行で、会社名と宛先は制御文字を含まない（C0・C1 の制御文字、双方向の"
                        "制御文字等の書式の文字、行と段落の区切り。宛先の行は改行で分ける）: " + "・".join(sorted(set(unsafe))))
    missing = [name for name, value in (("--source-offer-provider（提供元の会社名）", provider), ("--source-offer-address（宛先）", lines)) if not value]
    if missing and not trial:
        raise SbomError("正式の版には、一覧の 4 節の source code の提供の申し出に書く提供元の会社名と宛先が要る（%s が空。release の workflow は、"
                        "repository の Actions variables の SOURCE_OFFER_PROVIDER・SOURCE_OFFER_ADDRESS から渡す）" % "・".join(missing))
    return provider or OFFER_PLACEHOLDER[0], lines or [OFFER_PLACEHOLDER[1]], missing


def clamav_notes(clamav):
    """一覧の 1 節の終わりの、ClamAV の注（業務の言葉で書く）。license を表から書いた時は全てに従うことと UnRAR の有無を、いつも、ウイルスの
    定義（署名）が一式に含まれず起動の時に取ることを書く。"""
    notes = []
    if clamav.get("licensed"):
        notes += ["ClamAV（受け取った file の検査に使う software）は、1 節に並べた license の全てに従います（どれかを選ぶ物ではありません）。",
                  "全文は 2 節にあります（ClamAV の公式の source の COPYING.txt と COPYING/ の文）。GPL-2.0-only の文の末尾に、OpenSSL と",
                  "組み合わせることを許す例外の文がありますが、その例外が掛かるのは、その旨を書いた source の file だけです。"]
        if clamav.get("unrar"):
            notes += ["ClamAV の RAR 形式の展開の部品（UnRAR）の license は、オープンソースの license（自由な software の license）では",
                      "ありません。使い方に制限があり、この部品は、RAR の圧縮の方式を作り直すことと、RAR（WinRAR）と互換の圧縮の software を",
                      "作ることには使えません（2 節の COPYING/COPYING.unrar）。"]
        else:
            notes.append("ClamAV の RAR 形式の展開の部品（UnRAR）は、この版の image に含まれていないため、その license は載せていません。")
        if clamav.get("crates") is not None:
            notes += ["ClamAV には、Rust の言語で書かれた部品（crate）%d 件と、Rust の標準 library（std・core・alloc 等）が組み込まれています" % clamav["crates"],
                      "（1 節の「%s」と「%s」）。" % (CRATE_KIND, RUST_STD_KIND),
                      "部品のそれぞれの license は、その部品が宣言した物です（OR で並ぶ物は、どれかを選べる物、AND で並ぶ物は、全てに従う物です）。",
                      "全文は 2 節にあります（部品に入っている文。部品に license の文が無い物は、SPDX の一覧の標準の文を補い、部品に書かれた",
                      "著作者を添えました）。",
                      "Rust の標準 library は、ClamAV の build に使われた Rust の toolchain から組み込まれる物で、ClamAV の source の部品の一覧",
                      "（Cargo.lock）に載らないため、別の行にしました。版の番号は記録されていないため書いていません。license は、std・core・alloc",
                      "は MIT OR Apache-2.0 ですが、一緒に組み込まれる compiler_builtins が MIT AND Apache-2.0 WITH LLVM-exception 等を含むため、",
                      "全体を両方の条件（%s）で示しました。全文は 2 節にあります。" % clamav.get("rustStandardLibrary")]
        else:
            notes += ["ClamAV に組み込まれた Rust の言語で書かれた部品（crate）の license は、この版の一覧では分かっていません（NOASSERTION）。"]
    notes += ["ClamAV のウイルスの定義（署名）は、この一式に含まれていません（この一覧にも載せていません）。ClamAV が起動のたびに、ClamAV の",
              "配布元（または、社内の mirror・proxy）から取ります。"]
    return notes


def notices(collected, version, commit, gap, delegations=None, offer=None):
    """offer は (提供元の会社名, 宛先の行の list)。無ければ置き換えの文（試しの形）。"""
    provider, address = offer or (OFFER_PLACEHOLDER[0], [OFFER_PLACEHOLDER[1]])
    # dpkg の注は、image に dpkg の package がある時だけ書く（委ねる決定があっても、dpkg の package が無ければ書かない）
    dpkg = (delegations or {}).get("dpkg") if "dpkg" in collected.managers else None
    deb = "実行環境の OS（%s）の package" % os_label(collected, "dpkg") if "dpkg" in collected.managers else None
    lines = [
        "第三者の software の license の一覧",
        "",
        "製品: SES Manager Pro %s（%s）" % (version, commit),
        "",
        "この製品は、下の第三者の software を含みます。license は、配布された file に書かれている物を写しました。次の物だけは書き方が違います。",
        "- 選べる複数の license が宣言された物のうち、提供元が 1 つを選んだ物は、選んだ license を書き、出所に宣言と選んだ license を書きました。",
        "- license の全文が配布された file に無い物の一部は、公式の配布元が公開している文を 2 節に補いました。",
    ]
    if dpkg:
        lines.append("- %s は、%s と書きました。image の中のその package の copyright の file の通りという"
                     "意味です（1 節の終わりの注）。" % (deb, DELEGATED["dpkg"]))
    lines += [
        "複数の license が並ぶ物は、どれかを選べる物と、全てに従う物があります。それぞれの全文に従ってください。",
        "NOASSERTION は、配布された file から license が分からないという意味です（license が無いという意味ではありません）。",
        "",
        "=" * 100,
        "1. 一覧（名前・版・license・出所）",
        "=" * 100,
    ]
    kinds = []
    for row in collected.rows:
        if row[0] not in kinds:
            kinds.append(row[0])
    for kind in kinds:
        lines += ["", "[%s]" % kind, ""]
        for name, item_version, licenses, source in sorted({row[1:] for row in collected.rows if row[0] == kind}, key=lambda r: (r[0], r[1], r[2], r[3] or "")):
            lines.append("- %s %s : %s%s" % (name, item_version, "、".join(licenses), "（%s）" % source if source else ""))
    notes = []
    if dpkg:
        notes += ["%s の license と著作権の表示は、それぞれの image の中の /usr/share/doc/<package>/copyright に" % deb,
                  "あります（上の出所の path）。%s は、その file に書かれた license に従うという意味です。file の中の License: 欄と" % DELEGATED["dpkg"],
                  "/usr/share/common-licenses/ への参照は、package の一部の file・文書・package を作るための file にだけ掛かることがあるので、",
                  "package の license とはみなさず、SBOM の各 package の注記に参考として残しました（%s）。copyright の file が image に無い" % (DECISION % dpkg["checkedOn"]),
                  "package は NOASSERTION です。"]
    elif deb:
        notes += ["%s の license と著作権の表示は、それぞれの image の中の /usr/share/doc/<package>/copyright に" % deb,
                  "あります（この一覧では NOASSERTION と書きました）。"]
    if "jre" in collected.managers:
        notes.append("JRE（Java の実行環境）の license の全文は、image の中の /opt/java/openjdk/legal にあります。")
    if "apk" in collected.managers:
        notes.append("実行環境の OS（%s）の package は、OS の package の一覧に書かれた license の名前だけを書きました。" % os_label(collected, "apk"))
    if "clamav" in collected.managers:
        notes += clamav_notes(collected.clamav or {})
    if notes:
        lines += [""] + notes
    lines += ["", "=" * 100, "2. license と著作権の表示の全文（配布された file に入っている物と、公式の配布元の文）", "=" * 100]
    for number, (body, owners) in enumerate(collected.texts.values(), 1):
        lines += ["", "-" * 100, "[%d] %s" % (number, "、".join(owners)), "-" * 100, "", body]
    lines += ["", "=" * 100, "3. license の全文をこの一式に含めていない物", "=" * 100, "",
              "配布された file の中に license の全文が無い物です。全文は、それぞれの配布元が公開しています。", ""]
    for item in gap["missingText"]:
        lines.append("- %s %s : %s" % (item["name"], item["version"], "、".join(item["license"])))
    if collected.sources:
        # 前書きには、この版にある物の種類だけを挙げる
        scope = ["license が %s の系統の物（選べる license の物は、提供元が選んだ license か、並べた license のどれかがこの系統の物）"
                 % COPYLEFT_FAMILIES]
        if deb:
            scope.append("%s（license に依らず全て）" % deb)
        if "jre" in collected.managers:
            scope.append("JRE（Java の実行環境）")
        if "clamav" in collected.managers:
            scope.append("ClamAV（ウイルスの定義（署名）は、この一式に含まれていないため、この節の対象ではありません）")
        lines += ["", "=" * 100, "4. source の入手先", "=" * 100, "",
                  "この節の物は、次の物です。対応する source code は、各物の下の所から入手できます。"]
        lines += ["- " + item for item in scope]
        lines += ["",
                  "source code の提供の申し出:",
                  "提供元は、この版を最後に提供した日から少なくとも 3 年の間（この製品の保守を提供する期間がそれより長い時は、その期間が終わる",
                  "まで）、どなたからの求めにも応じて、この節の物の対応する source code の完全な写しを、機械で読める形で提供します。費用は、",
                  "媒体と送付の実費を超えません。",
                  "提供元: " + provider,
                  "求めの宛先: " + address[0]]
        lines += ["  " + line for line in address[1:]]
        lines.append("")
        for (name, item_version), (licenses, urls) in sorted(collected.sources.items()):
            lines.append("- %s %s（%s）" % (name, item_version, "、".join(licenses)))
            lines += ["  " + url for url in urls]
    return "\n".join(lines) + "\n"


def read_groups(path):
    groups = {}
    with open(path, encoding="utf-8") as stream:
        for line in stream:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split()
            if len(parts) != 2 or parts[0] in groups:
                raise SbomError("maven-groups.txt の行が違う: " + line)
            groups[parts[0]] = parts[1]
    return groups


def maven_license_rows(item):
    """maven-licenses.json の行の licenses（name と url）を、(license, 書かれたままの名前) にする。"""
    rows = item["licenses"]
    if (not isinstance(rows, list) or not rows
            or any(not isinstance(row, dict) or sorted(row) != ["name", "url"] or not all(isinstance(row[key], str) for key in row)
                   or not (row["name"].strip() or row["url"].strip()) or "${" in row["name"] + row["url"] for row in rows)):
        raise SbomError("maven-licenses.json の licenses は、name と url（どちらかは空でない。${} を含まない）の配列: %r" % (item,))
    found, declared = [], []
    for row in rows:
        value = normalized(row["name"], row["url"])
        if value not in found:
            found.append(value)
            declared.append(row["name"] or row["url"])
    return found, declared


def read_maven_licenses(path):
    """maven-licenses.json。libraries（JAR の pom.xml に license が無い library の、Maven の repository の pom と親の pom の license）は
    coordinate -> licenses・declared・declaredIn、nested（JAR に含まれる license の無い pom の license と、その根拠）は
    (含める JAR の coordinate, 含まれる pom の coordinate) -> licenses・declared・declaredIn・evidence。形が違えば、試しでも失敗する。"""
    with open(path, encoding="utf-8") as stream:
        table = json.load(stream)
    items = table.get("libraries") if isinstance(table, dict) else None
    if not isinstance(items, list):
        raise SbomError("maven-licenses.json に libraries の配列が無い")
    libraries = {}
    for item in items:
        if not isinstance(item, dict) or sorted(item) != ["coordinate", "declaredIn", "licenses"]:
            raise SbomError("maven-licenses.json の行の項目が違う（coordinate・declaredIn・licenses）: %r" % (item,))
        if not all(isinstance(item[key], str) and COORDINATE.match(item[key]) for key in ("coordinate", "declaredIn")):
            raise SbomError("maven-licenses.json の coordinate と declaredIn は「groupId:artifactId:版」: %r" % (item,))
        if item["coordinate"] in libraries:
            raise SbomError("maven-licenses.json に同じ coordinate が 2 つある: " + item["coordinate"])
        found, declared = maven_license_rows(item)
        libraries[item["coordinate"]] = {"licenses": found, "declared": declared, "declaredIn": item["declaredIn"]}
    items = table.get("nested", [])
    if not isinstance(items, list):
        raise SbomError("maven-licenses.json の nested は配列")
    nested = {}
    for item in items:
        if not isinstance(item, dict) or sorted(item) != ["coordinate", "declaredIn", "evidence", "in", "licenses"]:
            raise SbomError("maven-licenses.json の nested の行の項目が違う（coordinate・in・evidence・declaredIn・licenses）: %r" % (item,))
        if not all(isinstance(item[key], str) and COORDINATE.match(item[key]) for key in ("coordinate", "in", "declaredIn")):
            raise SbomError("maven-licenses.json の nested の coordinate・in・declaredIn は「groupId:artifactId:版」: %r" % (item,))
        if item["evidence"] not in NESTED_EVIDENCE:
            raise SbomError("maven-licenses.json の nested の evidence は %s のどれか: %r" % ("・".join(NESTED_EVIDENCE), item))
        if item["evidence"] == "Bundle-License" and item["declaredIn"] != item["in"]:
            raise SbomError("maven-licenses.json の nested の Bundle-License の行は、declaredIn を in（MANIFEST を持つ JAR）と同じにする: %r" % (item,))
        inner, outer = item["coordinate"].split(":"), item["in"].split(":")
        if item["evidence"] == "Bundle-License" and (inner[0], inner[2]) != (outer[0], outer[2]):
            raise SbomError("maven-licenses.json の nested の Bundle-License の行は、含まれる部品の groupId と版が in と同じ物だけ"
                            "（bundle の宣言は、別の project や別の版の部品の license にならない）: %r" % (item,))
        key = (item["in"], item["coordinate"])
        if key in nested:
            raise SbomError("maven-licenses.json の nested に同じ行が 2 つある: %s（%s に含まれる）" % (key[1], key[0]))
        found, declared = maven_license_rows(item)
        nested[key] = {"licenses": found, "declared": declared, "declaredIn": item["declaredIn"], "evidence": item["evidence"]}
    return {"libraries": libraries, "nested": nested, "texts": read_license_texts(table), "sources": read_license_sources(table)}


TEXT_FIELDS = ("coordinate", "license", "licenseText", "source")


def read_license_texts(table):
    """maven-licenses.json の texts（JAR の中に全文の無い library の license の全文を、同じ版の公式の文で補う行）。coordinate -> [行]。
    licenseText は JAR の licenses/ の下の file、source は取った公式の URL（同じ版の tag か配布物）。形が違えば、試しでも失敗する。"""
    items = table.get("texts", [])
    if not isinstance(items, list):
        raise SbomError("maven-licenses.json の texts は配列")
    texts, seen = {}, set()
    for item in items:
        if not isinstance(item, dict) or sorted(item) != sorted(TEXT_FIELDS):
            raise SbomError("maven-licenses.json の texts の行の項目が違う（%s）: %r" % ("・".join(TEXT_FIELDS), item))
        if any(not isinstance(item[field], str) or not item[field].strip() for field in TEXT_FIELDS):
            raise SbomError("maven-licenses.json の texts の行に空の項目がある: %r" % (item,))
        if not COORDINATE.match(item["coordinate"]):
            raise SbomError("maven-licenses.json の texts の coordinate は「groupId:artifactId:版」: %r" % (item,))
        if not spdx_expression(item["license"]) or " WITH " in item["license"]:
            raise SbomError("maven-licenses.json の texts の license は SPDX の id: %r" % (item,))
        if not item["source"].startswith("https://"):
            raise SbomError("maven-licenses.json の texts の source は、取った公式の https の URL: %r" % (item,))
        key = (item["coordinate"], item["license"])
        if key in seen:
            raise SbomError("maven-licenses.json の texts に同じ行が 2 つある: %r" % (item,))
        seen.add(key)
        texts.setdefault(item["coordinate"], []).append(item)
    return texts


SOURCE_FIELDS = ("coordinate", "urls")


def read_license_sources(table):
    """maven-licenses.json の sources（license が COPYLEFT_FAMILIES の系統の library の source の入手先。利用者の決定 D7）。
    coordinate -> 行。urls は、同じ版の Maven Central の sources の JAR（無ければ上流の tag）の https の URL（1 つ以上・重ならない・coordinate
    の版の文字列を含む。Maven Central の URL は、その coordinate の sources の JAR の置き場所と一字一句同じ）。形が違えば、試しでも失敗する。"""
    items = table.get("sources", [])
    if not isinstance(items, list):
        raise SbomError("maven-licenses.json の sources は配列")
    sources = {}
    for item in items:
        if not isinstance(item, dict) or sorted(item) != sorted(SOURCE_FIELDS):
            raise SbomError("maven-licenses.json の sources の行の項目が違う（%s）: %r" % ("・".join(SOURCE_FIELDS), item))
        if not isinstance(item["coordinate"], str) or not COORDINATE.match(item["coordinate"]):
            raise SbomError("maven-licenses.json の sources の coordinate は「groupId:artifactId:版」: %r" % (item,))
        urls = item["urls"]
        if (not isinstance(urls, list) or not urls or len(set(map(str, urls))) != len(urls)
                or any(not isinstance(url, str) or not re.match(r"\Ahttps://\S+\Z", url) for url in urls)):
            raise SbomError("maven-licenses.json の sources の urls は、重ならない https の URL の配列（1 つ以上）: %r" % (item,))
        version = item["coordinate"].split(":")[2]
        if any(version not in url for url in urls):
            raise SbomError("maven-licenses.json の sources の urls は、coordinate の版（%s）を含む: %r" % (version, item))
        if any(url.startswith(MAVEN_CENTRAL) and url != maven_sources_url(item["coordinate"]) for url in urls):
            raise SbomError("maven-licenses.json の sources の Maven Central の URL は、coordinate の sources の JAR の置き場所（%s）: %r"
                            % (maven_sources_url(item["coordinate"]), item))
        if item["coordinate"] in sources:
            raise SbomError("maven-licenses.json の sources に同じ coordinate が 2 つある: %r" % (item,))
        sources[item["coordinate"]] = item
    return sources


IMAGE_TEXT_FIELDS = ("file", "license", "licenseText", "sha256", "source")
CRATES_FIELDS = ("cargoLock", "excluded", "rows", "tarball", "target")
CRATE_ROW_FIELDS = ("license", "name", "source", "texts", "vendor", "version")
CRATE_TEXT_FIELDS = ("file", "licenseText", "licenses", "sha256")
SHA256 = re.compile(r"\A[0-9a-f]{64}\Z")


def pinned_text(tables, path, digest, owner):
    """JAR の licenses/ の下の全文。LF にした byte 列の SHA-256 が表の値（取った文を LF にした物）と違えば失敗する。"""
    body = tables.read(path, owner)
    actual = sha256(tables.files[path].replace(b"\r\n", b"\n"))
    if actual != digest:
        raise SbomError("license の全文の SHA-256 が表の値と違う（版を上げた時は、その版の文を取り直して表を直す）: %s（%s・表 %s・file %s）"
                        % (owner, path, digest, actual))
    return body


def read_crates(crates, version, tables):
    """image-licenses.json の clamav.crates（libclamav に組み込む Rust の部品。clamav_crates.py が上流の release の tarball から作る）。形・数・
    全文の SHA-256・license の式と全文の対応が違えば、試しでも失敗する。行を返す（texts の各行の body に全文）。"""
    if not isinstance(crates, dict) or sorted(crates) != sorted(CRATES_FIELDS):
        raise SbomError("image-licenses.json の clamav.crates の項目が違う（%s）: %r" % ("・".join(CRATES_FIELDS), sorted(crates) if isinstance(crates, dict) else crates))
    tarball, lock = crates["tarball"], crates["cargoLock"]
    url = CLAMAV_TARBALL % (version, version)
    if (not isinstance(tarball, dict) or sorted(tarball) != ["sha256", "signature", "signingKey", "size", "url"] or tarball["url"] != url
            or tarball["signature"] != url + ".sig" or not SHA256.match(str(tarball["sha256"])) or not isinstance(tarball["size"], int)
            or not re.match(r"\A[0-9A-F]{40}\Z", str(tarball["signingKey"]))):
        raise SbomError("image-licenses.json の clamav.crates.tarball は、その版の上流の release の tarball（%s）の url・signature・sha256・size と、"
                        "署名を確かめた鍵の signingKey: %r" % (url, tarball))
    if (not isinstance(lock, dict) or sorted(lock) != ["packages", "sha256", "workspace"] or not SHA256.match(str(lock["sha256"]))
            or not isinstance(lock["packages"], int) or not isinstance(lock["workspace"], list) or not lock["workspace"]):
        raise SbomError("image-licenses.json の clamav.crates.cargoLock は sha256・packages・workspace: %r" % (lock,))
    if crates["target"] != CRATE_TARGET:
        raise SbomError("image-licenses.json の clamav.crates.target は %s: %r" % (CRATE_TARGET, crates["target"]))
    seen = set()
    for item in crates["excluded"] if isinstance(crates["excluded"], list) else [None]:
        if (not isinstance(item, dict) or sorted(item) != ["name", "reasons", "version"] or not isinstance(item["reasons"], list) or not item["reasons"]
                or any(reason not in CRATE_EXCLUSIONS for reason in item["reasons"])):
            raise SbomError("image-licenses.json の clamav.crates.excluded の行は name・version・reasons（%s）: %r" % ("・".join(CRATE_EXCLUSIONS), item))
        seen.add((item["name"], item["version"]))
    rows = []
    for row in crates["rows"] if isinstance(crates["rows"], list) and crates["rows"] else [None]:
        if not isinstance(row, dict) or sorted(set(row) - {"declared"}) != sorted(CRATE_ROW_FIELDS):
            raise SbomError("image-licenses.json の clamav.crates.rows の行の項目が違う（%s と、任意の declared）: %r" % ("・".join(CRATE_ROW_FIELDS), row))
        owner = "%s %s（clamav %s の crate）" % (row["name"], row["version"], version)
        if not CRATE_NAME.match(str(row["name"])) or not CRATE_VERSION.match(str(row["version"])) or (row["name"], row["version"]) in seen:
            raise SbomError("image-licenses.json の clamav.crates の name と version の形が違うか、重なる: %r" % (row,))
        seen.add((row["name"], row["version"]))
        try:
            tree = parse_license_expression(row["license"])
        except (ValueError, TypeError) as error:
            raise SbomError("image-licenses.json の clamav.crates の license は SPDX の式（%s・例外 %s）: %s（%s）"
                            % ("・".join(sorted(CRATE_LICENSE_IDS)), "・".join(sorted(CRATE_EXCEPTIONS)), owner, error)) from None
        registry = CRATE_REGISTRY_SOURCE % (row["name"], row["name"], row["version"])
        if row["source"] != registry and not CRATE_GIT_SOURCE.match(str(row["source"])):
            raise SbomError("image-licenses.json の clamav.crates の source は crates.io の物（%s）か GitHub の commit: %r" % (registry, row))
        if not isinstance(row["texts"], list) or not row["texts"]:
            raise SbomError("image-licenses.json の clamav.crates の texts は配列（1 つ以上）: %s" % owner)
        covered, texts = set(), []
        for text in row["texts"]:
            standard = isinstance(text, dict) and text.get("file") is None
            fields = sorted(CRATE_TEXT_FIELDS + (("holders",) if standard else ()))
            if not isinstance(text, dict) or sorted(text) != fields or not isinstance(text["licenses"], list):
                raise SbomError("image-licenses.json の clamav.crates の texts の行の項目が違う（%s。SPDX の標準の文は file を null にし holders を足す）: %s %r"
                                % ("・".join(CRATE_TEXT_FIELDS), owner, text))
            if standard:
                match = SPDX_TEXT.match(str(text["licenseText"]))
                if not match or text["licenses"] != [match.group(1)] or not (text["holders"] is None or isinstance(text["holders"], str)):
                    raise SbomError("image-licenses.json の clamav.crates の SPDX の標準の文は licenses/spdx-<版>-<id>.txt で、licenses はその id だけ: %s %r" % (owner, text))
            elif (not isinstance(text["file"], str) or text["file"].startswith("/") or ".." in text["file"].split("/")
                  or not str(text["licenseText"]).startswith("licenses/clamav-%s-crate-" % version)):
                raise SbomError("image-licenses.json の clamav.crates の texts の file は crate の中の path、licenseText は licenses/clamav-%s-crate-…: %s %r"
                                % (version, owner, text))
            body = pinned_text(tables, text["licenseText"], text["sha256"], owner)
            # licenses は、全文の中身から分かる物（crate_text_licenses）だけ。file の文は分かる物と同じ、SPDX の標準の文はその id を含む
            readable = crate_text_licenses(body)
            if (text["licenses"] != readable) if not standard else (text["licenses"][0] not in readable):
                raise SbomError("image-licenses.json の clamav.crates の texts の licenses が、全文の中身から分かる license（%s）と違う: %s %r"
                                % ("・".join(readable) or "無し", owner, text["licenseText"]))
            covered.update(text["licenses"])
            texts.append(dict(text, body=body))
        if not expression_covered(tree, covered):
            raise SbomError("image-licenses.json の clamav.crates の全文が、license の式を満たさない（AND は全て、OR はどれかの全文が要る）: %s（%s・全文 %s）"
                            % (owner, row["license"], "・".join(sorted(covered)) or "無し"))
        rows.append(dict(row, texts=texts))
    # Cargo.lock の crate は、組み込む物・組み込まない物・workspace の member のどれかに必ず数える（行が欠けていれば止める）
    if len(seen) + len(lock["workspace"]) != lock["packages"]:
        raise SbomError("image-licenses.json の clamav.crates の行（組み込む %d・組み込まない %d・workspace %d）が、Cargo.lock の crate の数（%d）と合わない"
                        % (len(rows), len(seen) - len(rows), len(lock["workspace"]), lock["packages"]))
    return rows


def read_rust_standard_library(library, version, referenced, tables):
    """image-licenses.json の clamav.rustStandardLibrary（libclamav に組み込まれる Rust の標準 library。Cargo.lock に載らないため、clamav_crates.py
    は作らず、人が書く）。項目は license（SPDX の式。RUST_STD_LICENSE だけ）・copyright（著作権者）・texts（式を満たす全文）だけで、版は書かない
    （記録が無く、推測しない）。
    texts は、既に一式にある全文（referenced: ClamAV の license の文と crate の行が指す物）だけを重ならずに指し、SHA-256 と中身の license が表と
    同じでなければならない。形が違えば、試しでも失敗する。行を返す（texts の各行の body に全文）。"""
    owner = "%s（clamav %s）" % (RUST_STD_NAME, version)
    if not isinstance(library, dict) or sorted(library) != sorted(RUST_STD_FIELDS):
        raise SbomError("image-licenses.json の clamav.rustStandardLibrary の項目が違う（%s。版は記録が無いため書かない）: %r"
                        % ("・".join(RUST_STD_FIELDS), sorted(library) if isinstance(library, dict) else library))
    if not isinstance(library["copyright"], str) or not library["copyright"].strip():
        raise SbomError("image-licenses.json の clamav.rustStandardLibrary の copyright（著作権者）が空: %r" % (library["copyright"],))
    try:
        tree = parse_license_expression(library["license"])
    except (ValueError, TypeError) as error:
        raise SbomError("image-licenses.json の clamav.rustStandardLibrary の license は SPDX の式（%s・例外 %s）: %s（%s）"
                        % ("・".join(sorted(CRATE_LICENSE_IDS)), "・".join(sorted(CRATE_EXCEPTIONS)), owner, error)) from None
    if not isinstance(library["texts"], list) or not library["texts"]:
        raise SbomError("image-licenses.json の clamav.rustStandardLibrary の texts は配列（1 つ以上）: %s" % owner)
    covered, texts, seen = set(), [], set()
    for text in library["texts"]:
        if not isinstance(text, dict) or sorted(text) != sorted(RUST_STD_TEXT_FIELDS) or not isinstance(text["licenses"], list):
            raise SbomError("image-licenses.json の clamav.rustStandardLibrary の texts の行の項目が違う（%s）: %r" % ("・".join(RUST_STD_TEXT_FIELDS), text))
        if not isinstance(text["licenseText"], str) or text["licenseText"] not in referenced or text["licenseText"] in seen:
            raise SbomError("image-licenses.json の clamav.rustStandardLibrary の texts の licenseText は、既に一式にある全文（ClamAV の license の文か、"
                            "crate の行が指す物）で、重ならない: %r" % (text["licenseText"],))
        seen.add(text["licenseText"])
        body = pinned_text(tables, text["licenseText"], text["sha256"], owner)
        readable = crate_text_licenses(body)
        if text["licenses"] != readable:
            raise SbomError("image-licenses.json の clamav.rustStandardLibrary の texts の licenses が、全文の中身から分かる license（%s）と違う: %s"
                            % ("・".join(readable) or "無し", text["licenseText"]))
        covered.update(readable)
        texts.append(dict(text, body=body))
    if not expression_covered(tree, covered):
        raise SbomError("image-licenses.json の clamav.rustStandardLibrary の全文が、license の式を満たさない（AND は全て、OR はどれかの全文が要る）: %s（%s・全文 %s）"
                        % (owner, library["license"], "・".join(sorted(covered)) or "無し"))
    # 一覧と SBOM には式の理由（std・core・alloc と compiler_builtins の条件）を書くので、理由と合う式だけを受ける
    if library["license"] != RUST_STD_LICENSE:
        raise SbomError("image-licenses.json の clamav.rustStandardLibrary の license は %s（std・core・alloc の MIT OR Apache-2.0 と、一緒に組み込まれる "
                        "compiler_builtins の条件を合わせた物。式を変える時は、一覧と SBOM に書く理由の文も直す）: %s（%s）"
                        % (RUST_STD_LICENSE, owner, library["license"]))
    return dict(library, texts=texts)


def read_image_licenses(path, tables):
    """image-licenses.json（image の OS の package の一覧に出ない application の license。今は ClamAV だけ）。全文は JAR の licenses/ の
    下の物を読み（使った物に数える）、LF にした byte 列の SHA-256 が表の値と同じこと、全文の決まった license と TEXTS の形のある license は、
    その license の文と読めることを確かめる。crates（libclamav に組み込む Rust の部品）は read_crates が確かめる（無ければ None。一覧と SBOM で
    license の分からない物になり、正式の版を止める）。rustStandardLibrary（libclamav に組み込まれる Rust の標準 library）は
    read_rust_standard_library が確かめ、crates と両方あるか両方無いかでなければならない。形が違えば、試しでも失敗する。
    {"clamav": {"version": 版, "texts": [行（body に全文）], "crates": [行] か None, "rustStandardLibrary": 行か None}} を返す。"""
    with open(path, encoding="utf-8") as stream:
        table = json.load(stream)
    if not isinstance(table, dict) or sorted(key for key in table if key != "_comment") != ["clamav"]:
        raise SbomError("image-licenses.json は clamav の行だけを持つ")
    item = table["clamav"]
    if not isinstance(item, dict) or sorted(set(item) - {"crates", "rustStandardLibrary"}) != ["texts", "version"]:
        raise SbomError("image-licenses.json の clamav の項目が違う（version・texts と、crates・rustStandardLibrary）: %r"
                        % (sorted(item) if isinstance(item, dict) else item,))
    version, texts = item["version"], item["texts"]
    if not isinstance(version, str) or not re.match(r"\A[0-9]+(?:\.[0-9]+)+\Z", version):
        raise SbomError("image-licenses.json の clamav の version は版（1.4.7 の形）: %r" % (version,))
    if not isinstance(texts, list) or not texts:
        raise SbomError("image-licenses.json の clamav の texts は配列（1 つ以上）")
    rows, files = [], set()
    for row in texts:
        if not isinstance(row, dict) or sorted(set(row) - {"onlyWith"}) != sorted(IMAGE_TEXT_FIELDS):
            raise SbomError("image-licenses.json の texts の行の項目が違う（%s と、任意の onlyWith）: %r" % ("・".join(IMAGE_TEXT_FIELDS), row))
        if any(not isinstance(row[field], str) or not row[field].strip() for field in IMAGE_TEXT_FIELDS):
            raise SbomError("image-licenses.json の texts の行に空の項目がある: %r" % (row,))
        if "onlyWith" in row and row["onlyWith"] != "libclamunrar":
            raise SbomError("image-licenses.json の texts の onlyWith は libclamunrar だけ: %r" % (row,))
        name = row["license"]
        if not (name in IMAGE_LICENSE_IDS or LICENSE_REF.match(name) or (spdx_expression(name) and " WITH " not in name)):
            raise SbomError("image-licenses.json の texts の license は SPDX の id か LicenseRef-<名前>: %r" % (row,))
        if not re.match(r"\A(?:COPYING\.txt|COPYING/COPYING\.[A-Za-z0-9]+)\Z", row["file"]) or row["file"] in files:
            raise SbomError("image-licenses.json の texts の file は、COPYING.txt か COPYING/ の下の file（重ならない）: %r" % (row,))
        files.add(row["file"])
        if row["source"] != CLAMAV_TEXT_SOURCE % (version, row["file"]):
            raise SbomError("image-licenses.json の texts の source は、その版の上流の tag の file（%s）: %r"
                            % (CLAMAV_TEXT_SOURCE % (version, row["file"]), row))
        if not SHA256.match(row["sha256"]):
            raise SbomError("image-licenses.json の texts の sha256 は、取った文を LF にした byte 列の SHA-256（64 桁の小文字の 16 進）: %r" % (row,))
        body = pinned_text(tables, row["licenseText"], row["sha256"], "clamav " + version)
        family = text_family(name)
        if (family in FIXED_TEXT or any(spdx == family for _, spdx in TEXTS)) and not reads_as(body, name):
            raise SbomError("image-licenses.json の texts の全文が、その license の文と読めない: %s（%s・%s）" % (row["file"], name, row["licenseText"]))
        rows.append(dict(row, body=body))
    if "COPYING.txt" not in files:
        raise SbomError("image-licenses.json の texts に、ClamAV 本体の license（COPYING.txt）の行が無い")
    conditional = [row["file"] for row in rows if "onlyWith" in row]
    if conditional != ["COPYING/COPYING.unrar"]:
        raise SbomError("image-licenses.json の texts の onlyWith（libclamunrar）は、UnRAR の license（COPYING/COPYING.unrar）の行だけに付ける: %r"
                        % (conditional,))
    # crate を組み込む libclamav（Rust の staticlib を link する）には、Rust の標準 library も必ず組み込まれる。片方だけの表は、一覧が実物より
    # 少なくなるか、組み込まれた部品の表の無いまま標準 library だけを書くことになるので、試しでも止める
    if ("crates" in item) != ("rustStandardLibrary" in item):
        raise SbomError("image-licenses.json の clamav の crates と rustStandardLibrary は、両方書くか、両方書かない（crate を組み込む libclamav には、"
                        "Rust の標準 library も必ず組み込まれる）")
    crates = read_crates(item["crates"], version, tables) if "crates" in item else None
    referenced = {row["licenseText"] for row in rows} | {text["licenseText"] for row in crates or [] for text in row["texts"]}
    rust_std = read_rust_standard_library(item["rustStandardLibrary"], version, referenced, tables) if "rustStandardLibrary" in item else None
    return {"clamav": {"version": version, "texts": rows, "crates": crates, "rustStandardLibrary": rust_std}}


def write_json(path, value):
    with open(path, "w", encoding="utf-8", newline="\n") as stream:
        stream.write(json.dumps(value, ensure_ascii=False, indent=2, sort_keys=False) + "\n")


def generate(arguments):
    if not re.match(r"\A[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z\Z", arguments.timestamp):
        raise SbomError("--timestamp は UTC の 2026-12-01T00:00:00Z の形で書く")
    # 4 節の申し出の提供元の会社名と宛先（正式の版は、値が無ければ何も作らずに止まる）
    provider, address, placeholders = source_offer(arguments.source_offer_provider, arguments.source_offer_address, arguments.trial)
    allowances = read_allowances(arguments.allowances)
    elections = read_elections(arguments.allowances)
    delegations = read_delegations(arguments.allowances)
    layouts = {}
    for value in arguments.image:
        name, _, path = value.partition("=")
        if name not in IMAGES or name in layouts or not path:
            raise SbomError("--image は app・migrator・clamav を1回ずつ書く: " + value)
        layouts[name] = oci_layout.OciLayout(path)
    if set(layouts) != set(IMAGES):
        raise SbomError("--image が足りない: " + "、".join(sorted(set(IMAGES) - set(layouts))))
    with open(arguments.bundled, encoding="utf-8") as stream:
        table = json.load(stream)
    groups = read_groups(arguments.groups)
    pom_table = read_maven_licenses(arguments.maven_licenses)
    collected = Collected()
    used, used_poms = set(), set()
    with open(arguments.jar, "rb") as stream:
        jar_digest = sha256(stream.read())
    with zipfile.ZipFile(arguments.jar) as jar:
        libraries = [name for name in sorted(jar.namelist()) if name.startswith("BOOT-INF/lib/") and not name.endswith("/")]
        if not libraries:
            raise SbomError("JAR に library が無い（repackage した release の JAR を渡す）")
        # repo に置いた license の全文（src/main/resources/licenses）。表が指す物と過不足なく一致しなければ、最後に失敗する
        prefix = "BOOT-INF/classes/"
        files = {name[len(prefix):]: jar.read(name) for name in jar.namelist()
                 if name.startswith(prefix + LICENSE_DIRECTORY) and not name.endswith("/")}
        tables = LicenseTables(elections, pom_table["texts"], files, pom_table["sources"])
        components = [library_component(name, jar.read(name), groups, used, collected, pom_table, used_poms, tables) for name in libraries]
        unused = sorted(set(groups) - used)
        if unused:
            raise SbomError("maven-groups.txt に、JAR に無い library の行がある: " + "、".join(unused))
        unused = sorted(set(pom_table["libraries"]) - used_poms)
        if unused:
            raise SbomError("maven-licenses.json に、JAR に無い library の行がある（版を上げた時は Maven の repository の pom から直す）: " + "、".join(unused))
        unused = ["%s（%s に含まれる）" % (inner, container) for container, inner in sorted(set(pom_table["nested"]) - used_poms)]
        if unused:
            raise SbomError("maven-licenses.json の nested に、JAR に含まれない pom の行がある（版を上げた時は根拠から直す）: " + "、".join(unused))
        components += bundled_components(jar, table, collected, tables)
        # image の application の license の全文も JAR の licenses/ の下から読む（本物でない印の image の試しでも、表と全文を確かめる）
        image_licenses = read_image_licenses(arguments.image_licenses, tables)
        tables.check_used()
    application = document(arguments.version, arguments.timestamp, {
        "type": "application", "bom-ref": "application", "group": "com.ses", "name": "ses-manager-pro", "version": arguments.version,
        "hashes": [{"alg": "SHA-256", "content": jar_digest}], "properties": property_list(commit=arguments.commit),
    }, components)
    bundle = rds_ca_bundle()
    images = {name: image_sbom(name, layouts[name], arguments.version, arguments.commit, arguments.timestamp, jar_digest, collected, bundle,
                               delegations, image_licenses)
              for name in IMAGES}
    gap = gaps(collected)
    remaining, stale = blocking(gap, allowances)
    os.makedirs(os.path.join(arguments.out, "sbom"), exist_ok=True)
    write_json(os.path.join(arguments.out, "sbom", "application.cdx.json"), application)
    for name, value in images.items():
        write_json(os.path.join(arguments.out, "sbom", "image-%s.cdx.json" % name), value)
    with open(os.path.join(arguments.out, "THIRD-PARTY-NOTICES.txt"), "w", encoding="utf-8", newline="\n") as stream:
        stream.write(notices(collected, arguments.version, arguments.commit, gap, delegations, (provider, address)))
    write_json(os.path.join(arguments.out, "license-gaps.json"), dict(gap, formalBlocking=remaining, staleAllowances=stale))
    print("SBOM: library %d 件・同梱の file %d 項目・image %s" % (
        len(libraries), len(table["components"]), "、".join("%s %d 件" % (name, len(value["components"])) for name, value in images.items())))
    print("license が分からない物 %d 件・全文を含めていない物 %d 件・source の入手先の無い物 %d 件（license-gaps.json）"
          % (len(gap["unknownLicense"]), len(gap["missingText"]), len(gap["missingSource"])))
    for item in gap["unknownLicense"]:
        if item["kind"] in ("library", "同梱の file"):
            print("  NOASSERTION: %s %s" % (item["name"], item["version"]))
    for item in gap["missingText"]:
        print("  %s: %s %s（%s）" % (NOT_INCLUDED, item["name"], item["version"], "、".join(item["license"])))
    for item in gap["missingSource"]:
        print("  source の入手先が無い: %s %s（%s・%s）" % (item["name"], item["version"], item["kind"], "、".join(item["license"])))
    if placeholders:
        print("WARN 試しのため、一覧の 4 節の %s を置き換えの文にした（正式の版では値が要る）" % "・".join(placeholders), file=sys.stderr)
    # library と同梱の物の入手先は JAR と表だけで決まるので、試しでも止める（image の物は、本物の image でしか決まらないので正式の版だけ）
    unsupplied = ["%s %s" % (item["name"], item["version"]) for item in gap["missingSource"] if item["kind"] in ("library", "同梱の file")]
    if unsupplied:
        raise SbomError("source の入手先の無い library・同梱の物がある（試しでも止める。maven-licenses.json の sources に行を足すか、選べる license を"
                        "選ぶ）: %s" % ("、".join(unsupplied[:10]) + ("、…" if len(unsupplied) > 10 else "")))
    # 正式の納品物は、license の分からない物と、全文が要る license で全文の無い物を、人が確かめて許した物（license-allowances.json）の
    # 他に残さず、source の入手先が要るのに無い物を残さない。試しは報告だけ
    print("正式の納品物を止める不足 %d 件・どの不足にも当たらない許可の行 %d 件" % (len(remaining), len(stale)))
    if remaining or stale:
        if arguments.trial:
            print("WARN 試しのため続ける（正式の版では、この不足を補うか、確かめて license-allowances.json に書くまで失敗する）", file=sys.stderr)
        else:
            names = ["%s %s %s" % (item["gap"], item["name"], item["version"]) for item in remaining]
            names += ["使われない許可 %s %s" % (item["name"], item["version"]) for item in stale]
            raise SbomError("正式の納品物に license の不足が残る（%d 件。license-gaps.json の formalBlocking）: %s" % (
                len(names), "、".join(names[:10]) + ("、…" if len(names) > 10 else "")))


def main(argv):
    # Windows の既定の文字集合では日本語を出せないことがある
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description="SBOM と第三者の license の一覧を作る", allow_abbrev=False)
    parser.add_argument("--jar", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--image", action="append", required=True, help="名前=OCI layout の directory か tar")
    parser.add_argument("--timestamp", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--bundled", default=os.path.join(HERE, "bundled-components.json"))
    parser.add_argument("--groups", default=os.path.join(HERE, "maven-groups.txt"))
    parser.add_argument("--maven-licenses", default=os.path.join(HERE, "maven-licenses.json"))
    parser.add_argument("--allowances", default=os.path.join(HERE, "license-allowances.json"))
    parser.add_argument("--image-licenses", default=os.path.join(HERE, "image-licenses.json"))
    parser.add_argument("--trial", action="store_true", help="手動の試し（license の不足を報告だけにする）")
    # 一覧の 4 節の source code の提供の申し出に書く値（利用者の決定 D8。repo に書かず、release の workflow が repository の Actions variables
    # から渡す。正式の版は 2 つとも要る）
    parser.add_argument("--source-offer-provider", default="", help="提供元の会社名")
    parser.add_argument("--source-offer-address", default="", help="求めの宛先（住所・部署・会社の連絡用の mail address 等。複数の行でもよい）")
    arguments = parser.parse_args(argv)
    try:
        generate(arguments)
    except (SbomError, oci_layout.LayoutError, OSError, ValueError, KeyError) as error:
        print("FAIL SBOM を作れない: %s" % error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
