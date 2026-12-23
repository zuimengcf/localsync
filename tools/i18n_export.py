#!/usr/bin/env python3
"""
4.43 翻译流程工具：strings.xml（values/ 为英文基准、单一真源）<-> CSV 模板。

  导出：python3 tools/i18n_export.py export ar > ar.csv
        列：key, quantity, base(英文), current(该语言现有译文), translation(待填)
  回填：python3 tools/i18n_export.py import ar ar.csv
        只覆盖 translation 非空的条目；回填后请跑 tools/i18n_check.py（键 / 占位符一致性）。

CSV 可直接交给 Crowdin / 人工翻译。plurals 每个 quantity 一行。
"""
import csv, os, sys, xml.etree.ElementTree as ET

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RES = os.path.join(ROOT, "app/src/main/res")


def read(folder):
    p = os.path.join(RES, folder, "strings.xml")
    rows = {}
    if not os.path.exists(p): return rows
    for e in ET.parse(p).getroot():
        if e.get("translatable") == "false": continue
        if e.tag == "string": rows[(e.get("name"), "")] = "".join(e.itertext())
        elif e.tag == "plurals":
            for i in e: rows[(e.get("name"), i.get("quantity"))] = "".join(i.itertext())
    return rows


def export(lang):
    base, cur = read("values"), read("values-" + lang)
    w = csv.writer(sys.stdout)
    w.writerow(["key", "quantity", "base", "current", "translation"])
    for (k, q), v in base.items():
        w.writerow([k, q, v, cur.get((k, q), ""), ""])
    for (k, q), v in cur.items():
        if (k, q) not in base: w.writerow([k, q, base.get((k, "other"), ""), v, ""])


def esc(t):
    t = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    t = t.replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"').replace("\n", "\\n")
    if t[:1] in ("@", "?"): t = "\\" + t
    return '"' + t + '"' if t != t.strip() else t


def do_import(lang, path):
    p = os.path.join(RES, "values-" + lang, "strings.xml")
    tree = ET.parse(p); root = tree.getroot()
    upd = {(r["key"], r["quantity"]): r["translation"] for r in csv.DictReader(open(path, encoding="utf-8")) if r["translation"].strip()}
    n = 0
    for e in root:
        if e.tag == "string" and (e.get("name"), "") in upd:
            e.text = esc(upd[(e.get("name"), "")]); n += 1
        elif e.tag == "plurals":
            for i in e:
                if (e.get("name"), i.get("quantity")) in upd: i.text = esc(upd[(e.get("name"), i.get("quantity"))]); n += 1
    tree.write(p, encoding="utf-8", xml_declaration=True)
    print(f"updated {n} entries in values-{lang}; now run tools/i18n_check.py", file=sys.stderr)


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "export": export(sys.argv[2])
    elif len(sys.argv) >= 4 and sys.argv[1] == "import": do_import(sys.argv[2], sys.argv[3])
    else: print(__doc__); sys.exit(2)
