#!/usr/bin/env python3
"""
4.43 i18n 门禁（CI 用；Gradle 任务 :app:i18nCheck 在 preBuild 前调用）：
1. Kotlin 源码中不得出现含 CJK / 阿拉伯文字的字符串字面量（注释除外；行尾 `// i18n-ok` 豁免，如兼容旧数据的比对）；
2. 不得出现 Text("英文字面量") / contentDescription = "..." 这类硬编码界面文案（同样可用 i18n-ok 豁免）；
3. strings.xml：每个语言目录的键集合与基准（values/）一致（缺失 = MissingTranslation，多余 = ExtraTranslation），
   占位符（%1$s / %2$d …）逐条一致，plurals 每个语言都有 other。
用法：python3 tools/i18n_check.py [工程根]；有问题时非 0 退出。
"""
import os, re, sys, xml.etree.ElementTree as ET

root = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), "..")
src = os.path.join(root, "app/src/main/kotlin")
res = os.path.join(root, "app/src/main/res")
NATIVE = re.compile(r"[\u3000-\u303f\u4e00-\u9fff\uff00-\uffef\u0600-\u06ff]")
problems = []

def strip_comments(code):
    out, i, n = [], 0, len(code)
    in_str = None
    while i < n:
        c = code[i]
        if in_str:
            out.append(c)
            if c == "\\": out.append(code[i + 1:i + 2]); i += 2; continue
            if code.startswith(in_str, i):
                out.append(code[i + 1:i + len(in_str)]); i += len(in_str); in_str = None; continue
            i += 1; continue
        if code.startswith('"""', i): in_str = '"""'; out.append('"""'); i += 3; continue
        if c == '"': in_str = '"'; out.append(c); i += 1; continue
        if c == "'" and i + 2 < n:  # char literal
            j = code.find("'", i + 1)
            if 0 < j - i <= 7: out.append(code[i:j + 1]); i = j + 1; continue
        if code.startswith("//", i):
            j = code.find("\n", i); j = n if j < 0 else j
            if "i18n-ok" in code[i:j]: out.append(" //i18n-ok")
            i = j; continue
        if code.startswith("/*", i):
            j = code.find("*/", i + 2); j = n if j < 0 else j + 2
            out.append("\n" * code[i:j].count("\n")); i = j; continue
        out.append(c); i += 1
    return "".join(out)

LIT = re.compile(r'"((?:[^"\\\n]|\\.)*)"')
UI = re.compile(r'(?:\bText\(\s*|contentDescription\s*=\s*|\blabel\s*=\s*\{\s*Text\(\s*)"([^"$\\]*[A-Za-z]{2,}[^"]*)"')
ALLOW = {"localsync", "Wi-Fi", "mDNS", "FILE"}
for d, _, files in os.walk(src):
    for f in files:
        if not f.endswith(".kt"): continue
        p = os.path.join(d, f)
        code = strip_comments(open(p, encoding="utf-8").read())
        for ln, line in enumerate(code.split("\n"), 1):
            if "i18n-ok" in line: continue
            for m in LIT.finditer(line):
                if NATIVE.search(m.group(1)):
                    problems.append(f"{os.path.relpath(p, root)}:{ln}: hardcoded native text \"{m.group(1)[:40]}\"")
            for m in UI.finditer(line):
                if m.group(1) not in ALLOW:
                    problems.append(f"{os.path.relpath(p, root)}:{ln}: hardcoded UI text \"{m.group(1)[:40]}\"")

PH = re.compile(r"%(\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[sdfx%]")
def load(dirname):
    path = os.path.join(res, dirname, "strings.xml")
    if not os.path.exists(path): return None
    t = ET.parse(path).getroot()
    out = {}
    for e in t:
        name = e.get("name")
        if e.get("translatable") == "false": continue
        if e.tag == "string":
            out[name] = ("s", sorted(x for x in PH.findall("".join(e.itertext())) if x != "%"))
        elif e.tag == "plurals":
            qs = {i.get("quantity"): "".join(i.itertext()) for i in e}
            out[name] = ("p", qs)
    return out

base = load("values") or {}
locales = sorted(d for d in os.listdir(res) if d.startswith("values-") and load(d) is not None)
for loc in locales:
    tr = load(loc)
    for k in base.keys() - tr.keys(): problems.append(f"{loc}: MissingTranslation {k}")
    for k in tr.keys() - base.keys(): problems.append(f"{loc}: ExtraTranslation {k}")
    for k in base.keys() & tr.keys():
        if base[k][0] != tr[k][0]: problems.append(f"{loc}: {k} type mismatch"); continue
        if base[k][0] == "s":
            if base[k][1] != tr[k][1]: problems.append(f"{loc}: {k} placeholders {tr[k][1]} != base {base[k][1]}")
        else:
            if "other" not in tr[k][1]: problems.append(f"{loc}: plurals {k} lacks 'other'")
            bph = sorted(set(PH.findall(base[k][1].get("other", ""))))
            for q, txt in tr[k][1].items():
                tp = sorted(set(PH.findall(txt)))
                if not set(tp) <= set(bph): problems.append(f"{loc}: plurals {k}[{q}] placeholders {tp} not in base {bph}")

print(f"i18n check: {len(base)} keys in base, locales: {', '.join(locales) or '-'}")
for p in problems: print("  " + p)
print("OK" if not problems else f"{len(problems)} problem(s)")
sys.exit(1 if problems else 0)
