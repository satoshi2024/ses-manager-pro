#!/usr/bin/env python3
"""ClamAV の libclamav に組み込む Rust の部品（crate）の license の表を、上流の release の source の tarball から作る・照らす（ENT-REL-CLAMAV）。

    python3 -I scripts/release/clamav_crates.py --tarball <clamav-<版>.tar.gz>                      （照合）
    python3 -I scripts/release/clamav_crates.py --tarball <clamav-<版>.tar.gz> --write --signing-key <鍵の fingerprint>

前提: tarball は上流の release（GitHub の Cisco-Talos/clamav の release「clamav-<版>」の asset の clamav-<版>.tar.gz）で、その署名
（clamav-<版>.tar.gz.sig）を、ClamAV の公式の文書（docs.clamav.net の Installing の「Verify the signature」）が示す Talos の公開鍵で確かめた物。
この script は署名を確かめない（gpg で確かめてから渡す。--signing-key には、確かめた鍵の主鍵の fingerprint を書く）。tarball の中の code は
build も実行もしない。読むのは Cargo.lock・Cargo.toml と、.cargo/vendor の下の crate の license の file だけで、disk に展開しない。
Python 3.11 以上（Cargo.toml と Cargo.lock を標準の tomllib で読む）。

求める物: Alpine（x86_64・musl）で libclamav に link される crate。workspace の member（libclamav_rust）から、Cargo.lock の依存のうち、
その crate の Cargo.toml で通常の依存（[dependencies] と、対象の target に当たるか、当たるか分からない [target.<cfg>.dependencies]）として
書かれた物を辿る。build-dependencies・dev-dependencies・proc-macro の crate・他の OS や CPU だけの target の依存は辿らない。Cargo.lock は全ての
機能（feature）と target を合わせて解いた物なので、使われない optional の依存も含み得るが、入れる側に倒す（機能は解かない）。判断の付かない
cfg（fuzzing 等）も入れる側に倒す。

--write: image-licenses.json の clamav.crates と、src/main/resources/licenses/ の crate の全文（clamav-<版>-crate-*.txt）を書く（前の版の
crate の全文は消す）。全文は LF にし（BOM を除く）、同じ中身の全文は 1 つの file にして、最初の crate（名前・版・path の順）の名前を付ける。
license の file が無い crate と、file が license の式を満たさない crate は、式を満たす SPDX の標準の文（licenses/spdx-<SPDX の一覧の版>-<id>.txt。
SPDX の license-list-data の tag の text/<id>.txt を先に置いておく）を指し、Cargo.toml の authors（mail address を除く）を著作者として書く。
既定（照合）: tarball から求めた物が、表と全文の file と一字一句同じか。ClamAV の版、Cargo.lock の crate の版、tarball の SHA-256 のどれかが表と
違えば失敗する（版を上げた時は、新しい tarball の署名を確かめてから --write で作り直し、差分を人が見る）。

Cargo.lock に載らない Rust の標準 library（std・core・alloc 等。libclamav_rust は staticlib で、build に使った Rust の toolchain から標準 library
が必ず中に入る）は、この script が求める crate の表に入らない。表の clamav.rustStandardLibrary（license の式・著作権者・既に一式にある全文。
版は記録が無いため書かない）に人が書き、--write はそれを変えずに残す。照合は、その全文が tarball から求めた表の全文（ClamAV の license の
文か crate の行が指す物）を指し SHA-256 が同じかも見る（--write は、違えば WARN を出す。texts を直してから照合する）。
"""
import argparse
import hashlib
import json
import os
import re
import sys
import tarfile

HERE = os.path.dirname(os.path.abspath(__file__))
# -I（隔離の mode）では script の dir が sys.path に入らないので、repo の script の dir だけを足す（tarball の dir は足さない）
if HERE not in sys.path:
    sys.path.insert(0, HERE)
import generate_sbom  # noqa: E402
ROOT = os.path.dirname(os.path.dirname(HERE))
TABLE = os.path.join(HERE, "image-licenses.json")
LICENSES = os.path.join(ROOT, "src", "main", "resources", "licenses")
TARGET = "x86_64-unknown-linux-musl"
VENDOR = ".cargo/vendor/"
LICENSE_LIKE = re.compile(r"\A(?:LICEN[CS]E|COPYING|NOTICE|COPYRIGHT|UNLICENSE)", re.IGNORECASE)
# 対象の target（x86_64 の Linux の musl）で真になる cfg の値。target_vendor（unknown か alpine）と、他の名前（fuzzing・test 等）は分からない
# 物として入れる側に倒す。target_feature は x86_64 の既定の物だけを真にし、他は分からない物にする
CFG_VALUES = {"target_os": {"linux"}, "target_family": {"unix"}, "target_arch": {"x86_64"}, "target_env": {"musl"},
              "target_pointer_width": {"64"}, "target_endian": {"little"}, "target_has_atomic": {"8", "16", "32", "64", "ptr"}}
CFG_TOKEN = re.compile(r'\s*(?:(?P<word>[A-Za-z_][A-Za-z0-9_]*)|(?P<string>"[^"]*")|(?P<mark>[(),=]))')
DEPENDENCY_SECTIONS = {"dependencies": "normal", "build-dependencies": "build", "build_dependencies": "build",
                       "dev-dependencies": "dev", "dev_dependencies": "dev"}


class CrateError(Exception):
    """表を作れない・表と違う。"""


def toml(data, name):
    import tomllib
    try:
        return tomllib.loads(data.decode("utf-8"))
    except (UnicodeDecodeError, tomllib.TOMLDecodeError) as error:
        raise CrateError("%s を TOML として読めない: %s" % (name, error)) from None


def read_tarball(path):
    """(ClamAV の版, tarball の SHA-256, 大きさ, {tarball の中の path（最上位の dir を除く）: byte 列})。読むのは Cargo.lock・Cargo.toml と
    vendor の crate の license の file と、ClamAV の license の文（COPYING.txt と COPYING/ の下）だけ。"""
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    files, top = {}, None
    with tarfile.open(path, "r:gz") as tar:
        for member in tar:
            parts = member.name.split("/")
            if member.name.startswith("/") or ".." in parts:
                raise CrateError("tarball に使えない名前がある: " + member.name)
            top = top or parts[0]
            if parts[0] != top:
                raise CrateError("tarball の最上位の dir が 1 つでない: " + member.name)
            if not member.isreg() or len(parts) < 2:
                continue
            relative = "/".join(parts[1:])
            inside = relative[len(VENDOR):].split("/") if relative.startswith(VENDOR) else None
            keep = (relative in ("Cargo.lock", "COPYING.txt") or (len(parts) == 3 and parts[1] == "COPYING")
                    or (parts[-1] == "Cargo.toml" and (inside is None or len(inside) == 2)))
            # 試験・例・計測の dir の物は library に入らないので除く
            if (inside is not None and len(inside) >= 2 and inside[1] not in ("tests", "benches", "examples", "fuzz")
                    and any(LICENSE_LIKE.match(part) for part in inside[1:])):
                keep = True
            if keep:
                files[relative] = tar.extractfile(member).read()
    match = re.match(r"\Aclamav-([0-9]+(?:\.[0-9]+)+)\Z", top or "")
    if not match:
        raise CrateError("tarball の最上位の dir が clamav-<版> でない: %r" % (top,))
    return match.group(1), digest.hexdigest(), os.path.getsize(path), files


def evaluate_cfg(text):
    """cfg の式の値（True・False・分からなければ None）。"""
    tokens, position = [], 0
    while position < len(text):
        match = CFG_TOKEN.match(text, position)
        if not match:
            return None if text[position:].strip() else _evaluate(tokens)
        position = match.end()
        tokens.append(match.group("word") or match.group("string") or match.group("mark"))
    return _evaluate(tokens)


def _evaluate(tokens):
    index = [0]

    def peek():
        return tokens[index[0]] if index[0] < len(tokens) else None

    def take():
        index[0] += 1
        return tokens[index[0] - 1]

    def expression():
        word = take()
        if word in ("all", "any", "not") and peek() == "(":
            take()
            values = []
            while peek() != ")":
                values.append(expression())
                if peek() == ",":
                    take()
            take()
            if word == "not":
                return None if values[0] is None else not values[0]
            if word == "all":
                return False if False in values else (True if all(value is True for value in values) else None)
            return True if True in values else (False if all(value is False for value in values) else None)
        if peek() == "=":
            take()
            value = take().strip('"')
            if word in CFG_VALUES:
                return value in CFG_VALUES[word]
            if word == "target_feature" and value in ("sse", "sse2", "fxsr"):
                return True
            return None
        return {"unix": True, "windows": False}.get(word)

    try:
        value = expression()
    except (IndexError, AttributeError):
        return None
    return value if index[0] == len(tokens) else None


def target_applies(spec):
    if spec.startswith("cfg(") and spec.endswith(")"):
        return evaluate_cfg(spec[4:-1])
    return True if re.match(r"\Ax86_64-[a-z]+-linux-musl\Z", spec) else False


def declarations(manifest):
    """Cargo.toml の依存の宣言: package の名前 -> [(種類, 対象の target に当たるか)]。"""
    found = {}

    def section(table, applies):
        for key, kind in DEPENDENCY_SECTIONS.items():
            for alias, spec in (table.get(key) or {}).items():
                name = spec.get("package", alias) if isinstance(spec, dict) else alias
                found.setdefault(name, []).append((kind, applies))

    section(manifest, True)
    for spec, table in (manifest.get("target") or {}).items():
        section(table, target_applies(spec))
    return found


def proc_macro(manifest):
    library = manifest.get("lib") or {}
    return bool(library.get("proc-macro") or library.get("proc_macro"))


def normalized_text(data):
    """全文の file の byte 列を、repo に置く形（UTF-8・BOM 無し・LF）にする。"""
    text = data.decode("utf-8-sig") if not data.startswith(b"\xff\xfe") else data.decode("utf-16")
    return text.replace("\r\n", "\n").replace("\r", "\n").encode("utf-8")


def standard_texts(directory):
    """licenses/ の下の SPDX の標準の文: id -> (JAR の中の path, byte 列)。"""
    found = {}
    for name in sorted(os.listdir(directory)):
        match = generate_sbom.SPDX_TEXT.match("licenses/" + name)
        if match:
            with open(os.path.join(directory, name), "rb") as stream:
                found[match.group(1)] = ("licenses/" + name, stream.read().replace(b"\r\n", b"\n"))
    return found


def needed_standard(tree, covered, available):
    """式を満たすために足す SPDX の標準の文の id の list（満たせなければ None）。OR は左から、足さずに満たせる物か、足して満たせる物を選ぶ。"""
    kind = tree[0]
    if kind in ("id", "with"):
        name = generate_sbom.expression_leaf(tree)
        if name in covered:
            return []
        return [name] if name in available else None
    if kind == "and":
        needed = []
        for child in tree[1]:
            more = needed_standard(child, covered, available)
            if more is None:
                return None
            needed += [name for name in more if name not in needed]
        return needed
    options = [needed_standard(child, covered, available) for child in tree[1]]
    options = [option for option in options if option is not None]
    return min(options, key=len) if options else None


def compute(version, files, standards):
    """tarball の中身から、表の clamav.crates（tarball の項目を除く）と、置く全文（JAR の中の path -> byte 列）を作る。"""
    if "Cargo.lock" not in files or "Cargo.toml" not in files:
        raise CrateError("tarball に Cargo.lock か最上位の Cargo.toml が無い")
    workspace = toml(files["Cargo.toml"], "Cargo.toml").get("workspace") or {}
    members = workspace.get("members") or []
    lock = toml(files["Cargo.lock"], "Cargo.lock")
    packages = {(item["name"], item["version"]): item for item in lock.get("package", [])}
    by_name = {}
    for name, item_version in packages:
        by_name.setdefault(name, []).append(item_version)
    manifests, places, roots = {}, {}, []
    for member in members:
        manifest = toml(files.get(member + "/Cargo.toml", b""), member + "/Cargo.toml")
        key = (manifest["package"]["name"], manifest["package"]["version"])
        if key not in packages:
            raise CrateError("workspace の member が Cargo.lock に無い: %s %s" % key)
        manifests[key], places[key] = manifest, member
        roots.append(key)
    if not roots:
        raise CrateError("最上位の Cargo.toml に workspace の member が無い")
    for key in packages:
        if key in manifests:
            continue
        for candidate in (key[0], "%s-%s" % key):
            data = files.get(VENDOR + candidate + "/Cargo.toml")
            if data is not None:
                manifest = toml(data, VENDOR + candidate + "/Cargo.toml")
                if manifest["package"]["version"] == key[1]:
                    manifests[key], places[key] = manifest, VENDOR + candidate
                    break
        else:
            raise CrateError("Cargo.lock の crate の source が vendor に無い: %s %s" % key)

    def resolve(entry):
        parts = entry.split(" ")
        if len(parts) == 1:
            if len(by_name.get(parts[0], [])) != 1:
                raise CrateError("Cargo.lock の依存を 1 つに決められない: " + entry)
            return parts[0], by_name[parts[0]][0]
        return parts[0], parts[1]

    edges = {}
    for key, item in packages.items():
        declared = declarations(manifests[key])
        edges[key] = [(resolve(entry), declared.get(resolve(entry)[0], [])) for entry in item.get("dependencies", [])]
    included, queue = set(roots), list(roots)
    while queue:
        key = queue.pop()
        for target, kinds in edges[key]:
            # 宣言の見つからない依存は、判断が付かないので入れる側に倒す
            runtime = not kinds or any(kind == "normal" and applies is not False for kind, applies in kinds)
            if runtime and not proc_macro(manifests[target]) and target not in included:
                included.add(target)
                queue.append(target)
    excluded = []
    for key in sorted(set(packages) - included):
        reasons = set()
        if proc_macro(manifests[key]):
            reasons.add("proc-macro")
        for source in included:
            for target, kinds in edges[source]:
                if target == key:
                    for kind, applies in kinds:
                        reasons.add({"build": "build-dependencies", "dev": "dev-dependencies"}.get(kind) or ("other-target" if applies is False else ""))
        reasons.discard("")
        excluded.append({"name": key[0], "version": key[1], "reasons": sorted(reasons) or ["only-via-excluded"]})

    texts, owners, rows = {}, {}, []
    for key in sorted(included - set(roots)):
        manifest, place = manifests[key], places[key]
        declared_license = manifest["package"].get("license")
        if not declared_license:
            raise CrateError("crate の Cargo.toml に license の式が無い（license-file だけの crate は人が確かめる）: %s %s" % key)
        expression = re.sub(r"\s*/\s*", " OR ", declared_license.strip())
        try:
            tree = generate_sbom.parse_license_expression(expression)
        except ValueError as error:
            raise CrateError("crate の license の式を読めない: %s %s（%s・%s）" % (key[0], key[1], declared_license, error)) from None
        row = {"name": key[0], "version": key[1], "license": expression}
        if expression != declared_license:
            row["declared"] = declared_license
        source = packages[key].get("source", "")
        if source == "registry+https://github.com/rust-lang/crates.io-index":
            row["source"] = generate_sbom.CRATE_REGISTRY_SOURCE % (key[0], key[0], key[1])
        else:
            match = re.match(r"\Agit\+(https://github\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+?)(?:\.git)?(?:\?[^#]*)?#([0-9a-f]{40})\Z", source)
            if not match:
                raise CrateError("crate の source の形を知らない: %s %s（%s）" % (key[0], key[1], source))
            row["source"] = "%s/tree/%s" % match.groups()
        row["vendor"] = place[len(VENDOR):]
        row["texts"], covered = [], set()
        prefix = place + "/"
        for path in sorted(name for name in files if name.startswith(prefix) and name != prefix + "Cargo.toml"):
            body = normalized_text(files[path])
            digest = hashlib.sha256(body).hexdigest()
            inside = path[len(prefix):]
            if digest not in texts:
                stored = "licenses/clamav-%s-crate-%s-%s-%s%s" % (version, key[0], key[1], inside.replace("/", "-"),
                                                                   "" if inside.lower().endswith(".txt") else ".txt")
                texts[digest] = (stored, body)
            found = generate_sbom.crate_text_licenses(body.decode("utf-8"))
            covered.update(found)
            row["texts"].append({"file": inside, "licenses": found, "licenseText": texts[digest][0], "sha256": digest})
        needed = needed_standard(tree, covered, standards)
        if needed is None:
            raise CrateError("crate の license の式を、crate の全文と SPDX の標準の文で満たせない: %s %s（%s・全文 %s）"
                             % (key[0], key[1], expression, "・".join(sorted(covered)) or "無し"))
        authors = [re.sub(r"\s*<[^>]*>", "", author).strip() for author in manifest["package"].get("authors", [])]
        for name in needed:
            stored, body = standards[name]
            row["texts"].append({"file": None, "licenses": [name], "licenseText": stored, "sha256": hashlib.sha256(body).hexdigest(),
                                 "holders": "、".join(author for author in authors if author) or None})
        rows.append(row)
    section = {
        "cargoLock": {"sha256": hashlib.sha256(files["Cargo.lock"]).hexdigest(), "packages": len(packages),
                      "workspace": sorted("%s %s" % key for key in roots)},
        "target": TARGET, "excluded": excluded, "rows": rows,
    }
    return section, {stored: body for stored, body in texts.values()}


def dumped(table):
    """image-licenses.json の形（行は 1 行ずつ）。"""
    line = lambda value: json.dumps(value, ensure_ascii=False)
    clamav = table["clamav"]
    out = ["{", '  "_comment": %s,' % line(table["_comment"]), '  "clamav": {', '    "version": %s,' % line(clamav["version"]), '    "texts": [']
    out += ["      %s%s" % (line(row), "," if index < len(clamav["texts"]) - 1 else "") for index, row in enumerate(clamav["texts"])]
    out.append("    ]%s" % ("," if "crates" in clamav or "rustStandardLibrary" in clamav else ""))
    if "crates" in clamav:
        crates = clamav["crates"]
        out += ['    "crates": {', '      "tarball": %s,' % line(crates["tarball"]), '      "cargoLock": %s,' % line(crates["cargoLock"]),
                '      "target": %s,' % line(crates["target"]), '      "excluded": [']
        out += ["        %s%s" % (line(row), "," if index < len(crates["excluded"]) - 1 else "") for index, row in enumerate(crates["excluded"])]
        out += ["      ],", '      "rows": [']
        out += ["        %s%s" % (line(row), "," if index < len(crates["rows"]) - 1 else "") for index, row in enumerate(crates["rows"])]
        out += ["      ]", "    }%s" % ("," if "rustStandardLibrary" in clamav else "")]
    if "rustStandardLibrary" in clamav:
        # Rust の標準 library の行は、この script では作らず（Cargo.lock に載らない）、人が書いた物をそのまま残す
        out.append('    "rustStandardLibrary": %s' % line(clamav["rustStandardLibrary"]))
    out += ["  }", "}"]
    return "\n".join(out) + "\n"


TEXT_KEYS = ("file", "license", "licenseText", "sha256", "source", "onlyWith")


def repo_text(directory, stored):
    """repo に置いた全文（LF にした byte 列。無ければ None）。"""
    path = os.path.join(directory, stored[len("licenses/"):])
    if not os.path.isfile(path):
        return None
    with open(path, "rb") as stream:
        return stream.read().replace(b"\r\n", b"\n")


def copying_digests(clamav, files, directory):
    """表の texts（ClamAV の COPYING.txt と COPYING/ の文）の file ごとの SHA-256（tarball の文を LF にした物）。repo に置いた全文が tarball の
    文と違うか、tarball に無ければ失敗する（全文は上流の tag から取った物で、署名を確かめた tarball の物と一字一句同じでなければならない）。"""
    found = {}
    for row in clamav.get("texts") or []:
        if row.get("file") not in files:
            raise CrateError("tarball に ClamAV の license の文が無い: %s" % row.get("file"))
        body = normalized_text(files[row["file"]])
        if repo_text(directory, row["licenseText"]) != body:
            raise CrateError("repo の ClamAV の license の全文が、tarball の文と違う: %s（%s）" % (row["licenseText"], row["file"]))
        found[row["file"]] = hashlib.sha256(body).hexdigest()
    extra = sorted(name for name in files if (name == "COPYING.txt" or name.startswith("COPYING/")) and name not in found)
    if extra:
        raise CrateError("tarball に、表の texts に無い ClamAV の license の文がある（全文を取って行を足す）: " + "、".join(extra))
    return found


def standard_library_problems(clamav, section, bodies, standards, directory):
    """表の rustStandardLibrary（libclamav に組み込まれる Rust の標準 library。Cargo.lock に載らないため、この script は作らず、--write も変えずに
    残す）の全文が、tarball から求めた表でも一式にある全文（ClamAV の license の文か crate の行が指す物）を指し、SHA-256 が同じか。違う物の
    list（行が無ければ、それも違う物にする）。"""
    library = clamav.get("rustStandardLibrary")
    if not isinstance(library, dict):
        return ["表に clamav.rustStandardLibrary（Rust の標準 library の行。人が書く）が無い"]
    referenced = ({row.get("licenseText") for row in clamav.get("texts") or []}
                  | {text["licenseText"] for row in section["rows"] for text in row["texts"]})
    known = dict(bodies)
    known.update({stored: body for stored, body in standards.values()})
    problems = []
    for text in library.get("texts") or []:
        path = text.get("licenseText") if isinstance(text, dict) else None
        body = None
        if isinstance(path, str) and path in referenced:
            body = known[path] if path in known else repo_text(directory, path)
        if body is None or hashlib.sha256(body).hexdigest() != text.get("sha256"):
            problems.append("Rust の標準 library の全文が、tarball から求めた表の全文（ClamAV の license の文か crate の行が指す物）を指していないか、"
                            "SHA-256 が違う: %s" % (path,))
    return problems


def run(arguments):
    with open(arguments.table, encoding="utf-8") as stream:
        table = json.load(stream)
    clamav = table.get("clamav") or {}
    version, digest, size, files = read_tarball(arguments.tarball)
    if version != clamav.get("version"):
        raise CrateError("tarball の ClamAV の版（%s）が、表（image-licenses.json）の版（%s）と違う" % (version, clamav.get("version")))
    section, bodies = compute(version, files, standard_texts(arguments.licenses))
    url = generate_sbom.CLAMAV_TARBALL % (version, version)
    copying = copying_digests(clamav, files, arguments.licenses)
    if arguments.write:
        if not re.match(r"\A[0-9A-F]{40}\Z", arguments.signing_key or ""):
            raise CrateError("--write には、tarball の署名を確かめた鍵の主鍵の fingerprint（40 桁の大文字の 16 進）を --signing-key で渡す")
        section = dict({"tarball": {"url": url, "sha256": digest, "size": size, "signature": url + ".sig", "signingKey": arguments.signing_key}},
                       **section)
        clamav["crates"] = section
        clamav["texts"] = [{key: dict(row, sha256=copying[row["file"]])[key] for key in TEXT_KEYS if key in row or key == "sha256"}
                           for row in clamav["texts"]]
        for name in os.listdir(arguments.licenses):
            if re.match(r"\Aclamav-.+-crate-", name) and "licenses/" + name not in bodies:
                os.remove(os.path.join(arguments.licenses, name))
                print("消した: licenses/" + name)
        for stored, body in sorted(bodies.items()):
            with open(os.path.join(arguments.licenses, stored[len("licenses/"):]), "wb") as stream:
                stream.write(body)
        with open(arguments.table, "w", encoding="utf-8", newline="\n") as stream:
            stream.write(dumped(table))
        print("書いた: crate %d 件（組み込まない物 %d 件）・全文 %d file" % (len(section["rows"]), len(section["excluded"]), len(bodies)))
        # Rust の標準 library の行は変えずに残す。新しい全文を指していなければ、人が texts を直してから照合の mode で確かめる（SBOM の生成も止まる）
        for problem in standard_library_problems(clamav, section, bodies, standard_texts(arguments.licenses), arguments.licenses):
            print("WARN %s。clamav.rustStandardLibrary の texts を、書いた全文のどれかに直す" % problem)
        return 0
    recorded = clamav.get("crates")
    if not isinstance(recorded, dict):
        raise CrateError("表（image-licenses.json）に clamav.crates が無い（--write で作る）")
    problems = ["ClamAV の license の文の SHA-256 が表と違う: %s（表 %s・tarball %s）" % (row["file"], row.get("sha256"), copying[row["file"]])
                for row in clamav["texts"] if row.get("sha256") != copying[row["file"]]]
    tarball = recorded.get("tarball") or {}
    if (tarball.get("url"), tarball.get("sha256"), tarball.get("size")) != (url, digest, size):
        problems.append("tarball の URL・SHA-256・大きさが表と違う（表 %s・%s・%s）" % (tarball.get("url"), tarball.get("sha256"), tarball.get("size")))
    locked = {(row["name"], row["version"]) for row in section["rows"]} | {(row["name"], row["version"]) for row in section["excluded"]}
    listed = {(row.get("name"), row.get("version")) for row in recorded.get("rows", []) + recorded.get("excluded", [])}
    for name in sorted({key[0] for key in locked ^ listed}):
        problems.append("Cargo.lock の crate の版と表の版が違う: %s（Cargo.lock %s・表 %s）" % (
            name, "・".join(sorted(v for n, v in locked if n == name)) or "無し", "・".join(sorted(v for n, v in listed if n == name)) or "無し"))
    for key in ("cargoLock", "target", "excluded", "rows"):
        if recorded.get(key) != section[key] and not (key in ("excluded", "rows") and locked != listed):
            problems.append("表の clamav.crates.%s が、tarball から求めた物と違う" % key)
    for stored, body in sorted(bodies.items()):
        if repo_text(arguments.licenses, stored) != body:
            problems.append("全文の file が tarball の文と違うか、無い: " + stored)
    problems += standard_library_problems(clamav, section, bodies, standard_texts(arguments.licenses), arguments.licenses)
    if problems:
        raise CrateError("表が tarball と合わない:\n  " + "\n  ".join(problems))
    print("OK   表は tarball と合う: crate %d 件（組み込まない物 %d 件）・全文 %d file" % (len(section["rows"]), len(section["excluded"]), len(bodies)))
    return 0


def main(argv):
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description="ClamAV の Rust の部品（crate）の license の表を作る・照らす", allow_abbrev=False)
    parser.add_argument("--tarball", required=True)
    parser.add_argument("--table", default=TABLE)
    parser.add_argument("--licenses", default=LICENSES)
    parser.add_argument("--write", action="store_true")
    parser.add_argument("--signing-key")
    arguments = parser.parse_args(argv)
    if sys.version_info < (3, 11):
        print("FAIL Python 3.11 以上が要る（Cargo.toml を標準の tomllib で読む）", file=sys.stderr)
        return 2
    try:
        return run(arguments)
    except (CrateError, OSError, tarfile.TarError, KeyError, TypeError) as error:
        print("FAIL %s" % error, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
