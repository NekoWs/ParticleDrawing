"""Render one JAR's prefiltered stable.tsv (compare.py rows, no header) as offline HTML."""

import argparse
from collections import defaultdict
import csv
from dataclasses import dataclass, field
from html import escape
from pathlib import Path
import re
import subprocess
from urllib.parse import quote

from compare import FINAL, INTERFACE, STATIC, SYNTHETIC, public_candidate


PRIMITIVES = dict(zip("BCDFIJSZ", "byte char double float int long short boolean".split()))
TYPE = re.compile(r"(\[*)([BCDFIJSZ]|L[^.;\[()\s]+;)")


def descriptor(text, method):
    """Read JVM types, retaining '/' until rendering to distinguish packages from inner classes."""
    pos = 0

    def read_type():
        nonlocal pos
        match = TYPE.match(text, pos)
        if not match:
            raise ValueError(f"Invalid descriptor: {text}")
        pos = match.end()
        dimensions, token = match.groups()
        return PRIMITIVES.get(token, token[1:-1]) + "[]" * len(dimensions)

    args = []
    if method:
        if not text.startswith("("):
            raise ValueError(f"Invalid method descriptor: {text}")
        pos += 1
        while not text.startswith(")", pos):
            args.append(read_type())
        pos += 1
        if text[pos:] == "V":
            return args, "void"
    result = read_type()
    if pos != len(text):
        raise ValueError(f"Trailing data in descriptor: {text}")
    return args, result


@dataclass
class ApiType:
    source: str
    label: str = "类"
    members: dict = field(default_factory=lambda: defaultdict(list))


def load(path):
    classes = {}
    jars = set()
    with path.open(encoding="utf8", newline="") as stream:
        rows = csv.reader(stream, delimiter="\t")
        for row in rows:
            if not row:
                continue
            try:
                _, jar, source, owner, kind, name, desc, bits, _, _ = row
                jars.add(jar)
                access = int(bits)
                # ACC_BRIDGE alone is also used for public interface forwarders. Likewise,
                # @JvmOverloads and @JvmStatic often have no member visibility in metadata.
                if access & SYNTHETIC or owner.endswith("$DefaultImpls") or not public_candidate(row, {}):
                    continue
                if kind == "method" and (name.endswith("$default") or
                                         (name == "<init>" and "Lkotlin/jvm/internal/DefaultConstructorMarker;" in desc)):
                    continue
                api = classes.setdefault(owner, ApiType(source))
                if kind == "class":
                    api.label = "接口" if access & INTERFACE else "枚举" if access & 0x4000 else "类"
                elif kind in ("field", "method"):
                    args, result = descriptor(desc, kind == "method")
                    api.members[kind, name].append((args, result, access))
                else:
                    raise ValueError(f"Unknown row kind: {kind}")
            except ValueError as error:
                raise ValueError(f"{path}:{rows.line_num}: {error}") from error
    if not classes or len(jars) != 1:
        raise ValueError("Expected a nonempty stable inventory for one JAR")
    return jars.pop(), classes


def git_sources():
    """Resolve only paths tracked at the linked revision. Git is optional for rendering."""
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=Path(__file__).resolve().parents[2],
                                       encoding="utf8", stderr=subprocess.DEVNULL)

    try:
        origin = git("remote", "get-url", "origin").strip()
        repo = re.fullmatch(r"(?:https://github\.com/|git@github\.com:)([\w.-]+/[\w.-]+?)(?:\.git)?", origin)
        if not repo:
            return "", {}
        revision = git("rev-parse", "HEAD").strip()
        paths = git("ls-tree", "-rz", "--name-only", revision).split("\0")
    except (OSError, subprocess.CalledProcessError, UnicodeError):
        return "", {}
    files = defaultdict(list)
    for path in paths:
        if path.endswith(".kt"):
            files[path.rsplit("/", 1)[-1]].append(path)
    return f"https://github.com/{repo[1]}/blob/{revision}/", files


def source_link(base, files, package, source):
    suffix = f"/{package}/{source}"
    matches = [p for p in files.get(source, []) if p.endswith(suffix)]
    if len(matches) != 1:
        return escape(source) if source != "-" else ""
    path = matches[0]
    return f'<a href="{escape(base + quote(path))}">{escape(path)} ↗</a>'


def java(name):
    return escape(name.replace("/", ".").replace("$", "."))


def ambiguous_names(classes):
    # In particular, the core and Minecraft Vec3 types must be distinguishable even in compact mode.
    packages = defaultdict(set)
    for api in classes.values():
        for group in api.members.values():
            for args, result, _ in group:
                for name in [*args, result]:
                    package, _, short = name.rstrip("[]").rpartition("/")
                    packages[short].add(package)
    return {name for name, origins in packages.items() if len(origins) > 1}


def java_type(name, ambiguous):
    package, _, short = name.rpartition("/")
    if not package or short.rstrip("[]") in ambiguous:
        return java(name)
    return f'<abbr title="{java(name)}"><span>{java(package)}.</span>{java(short)}</abbr>'


def member_group(owner, kind, name, signatures, ambiguous):
    constructor = name == "<init>"
    label = "构造器" if constructor else "字段" if kind == "field" else "方法"
    if len(signatures) > 1:
        label += f" · {len(signatures)} 重载"
    lines = []
    for args, result, access in sorted(signatures, key=lambda s: (len(s[0]), *s)):
        signature = "protected " if access & 4 else ""
        if access & STATIC:
            signature += "<em>static</em> "
        if kind == "field" and access & FINAL:
            signature += "final "
        if not constructor:
            signature += java_type(result, ambiguous) + " "
        signature += f'<b>{java(owner.split("$")[-1]) if constructor else escape(name)}</b>'
        if kind == "method":
            signature += "(" + ", ".join(java_type(arg, ambiguous) for arg in args) + ")"
        lines.append(f"<code>{signature}</code>")
    return f'<div class="member"><small>{label}</small><div>{"".join(lines)}</div></div>'


def render(jar, classes):
    base, files = git_sources()
    ambiguous = ambiguous_names(classes)
    index, articles = [], []
    count = 0
    for owner in sorted(classes, key=lambda k: (k.rsplit("/", 1)[-1].lower(), k)):
        api = classes[owner]
        package, _, short = owner.rpartition("/")
        source = source_link(base, files, package, api.source)
        index.append(f'<a href="#{java(owner)}" title="{java(owner)}">{java(short)}</a>')
        members = []
        for (kind, name), signatures in sorted(api.members.items()):
            members.append(member_group(short, kind, name, signatures, ambiguous))
            count += len(signatures)
        articles.append(f'''<article id="{java(owner)}">
<header><small>{java(package)}</small><h2>{java(short)} <small>{api.label}</small></h2>
<div class="source">{source}</div></header>{"".join(members)}</article>''')
    return f'''<!doctype html>
<html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>ParticleDrawing · JVM API 参考</title><style>{STYLE}</style>
<body><header><strong>ParticleDrawing</strong> · {escape(jar)}
<h1>JVM API 参考</h1>
<p>本构件稳定范围内的 {len(classes)} 个类型、{count} 个成员。按 Java 调用顺序列出参数类型，static 表示静态成员。</p>
<p>仅列本类型声明的 JVM 签名，泛型已擦除。参数名、可空性和默认值请查 Kotlin 源码（链接需联网）。</p></header>
<div class="bar"><input id="search" type="search" aria-label="搜索类名或成员" placeholder="搜索类名或成员，如 Draw.circle" autocomplete="off">
<output aria-live="polite"></output><label><input id="full" type="checkbox"> 显示完整包名</label></div>
<main><nav aria-label="类型索引">{"".join(index)}</nav><div>
<p id="empty" hidden>没有匹配的类型或成员。请换个关键词或清空搜索框。</p>
{"".join(articles)}</div></main><script>{SCRIPT}</script></body></html>'''


STYLE = """
:root { color-scheme: light dark; --bg:#f5f7fa; --card:#fff; --ink:#162b41; --dim:#53667a;
        --line:#dae2ea; --accent:#006d69; --tint:#e2f5f0; --keyword:#7d409e }
@media (prefers-color-scheme:dark) {
  :root { --bg:#10171f; --card:#17222e; --ink:#e1ecf6; --dim:#a3b5c8; --line:#304457;
          --accent:#6ae0cc; --tint:#163a3a; --keyword:#d9adff }
}
* { box-sizing:border-box }
body { background:var(--bg); color:var(--ink); max-width:1280px; margin:auto; padding:2rem 4%;
       font:15px/1.6 system-ui,sans-serif; overflow-wrap:anywhere }
strong,b,a { color:var(--accent) }
a { text-decoration:none }
a:hover { text-decoration:underline }
h1,h2,p { margin:.25rem 0 }
p,small,.source,label,output { color:var(--dim); font-size:.88rem; font-weight:400 }
.bar { position:sticky; top:0; z-index:1; display:flex; align-items:center; gap:1rem;
       background:var(--bg); padding:1rem 0; flex-wrap:wrap }
input { accent-color:var(--accent) }
#search,article { background:var(--card); border:1px solid var(--line); border-radius:12px }
#search { color:inherit; font:inherit; flex:auto; padding:.65rem 1rem; min-width:0 }
main { display:grid; grid-template-columns:22% minmax(0,1fr); gap:1.2rem }
nav { position:sticky; top:5.5rem; max-height:calc(100vh - 7rem); overflow:auto; align-self:start }
nav a:not([hidden]) { display:block; color:inherit; padding:.3rem .6rem; border-radius:6px; font-size:.87rem }
nav a:hover,article:target header { background:var(--tint) }
article { scroll-margin-top:5.5rem; margin-bottom:1.4rem; overflow:hidden }
article header,.member { padding:1rem 1.25rem }
.source { font-size:.8rem }
.member { border-top:1px solid var(--line); display:grid; grid-template-columns:7rem 1fr; gap:.5rem }
code { display:block; font:14px/1.75 ui-monospace,Consolas,monospace }
code+code { border-top:1px dashed var(--line); margin-top:.6rem; padding-top:.6rem }
em { font-style:normal; color:var(--keyword) }
abbr[title] { text-decoration:none; cursor:help }
@media (max-width:760px) {
  main,.member { display:block }
  nav { position:static; max-height:9rem; margin-bottom:1rem }
  .bar { gap:.45rem }
  #search { flex-basis:100% }
  article { scroll-margin-top:8rem }
}
body:not(.full) abbr span,[hidden] { display:none }
"""

SCRIPT = """
const search = document.querySelector('#search'), full = document.querySelector('#full');
const links = document.querySelectorAll('nav a');
const index = Array.from(document.querySelectorAll('article'), (article, i) => {
  const owner = links[i].textContent.toLowerCase();
  const prefix = article.id.slice(0, -owner.length).toLowerCase();
  const members = Array.from(article.querySelectorAll('.member'), row =>
    [row, owner + '.' + row.querySelector('b').textContent.toLowerCase()]);
  return {article, owner, prefix, members};
});
function filter() {
  const terms = search.value.trim().toLowerCase().replaceAll('$', '.').split(/\\s+/);
  let count = 0;
  index.forEach(({article, owner, prefix, members}, i) => {
    // Only search packages for qualified names: "Draw" occurs in every ParticleDrawing package.
    const matches = text => terms.every(t => text.includes(t) || (t.includes('.') && (prefix + text).includes(t)));
    let show = matches(owner);
    for (const [row, key] of members) {
      row.hidden = !matches(key);
      if (!row.hidden) show = true;
    }
    links[i].hidden = article.hidden = !show;
    if (show) count++;
  });
  document.querySelector('output').textContent = `${count} / ${index.length} 个类型`;
  document.querySelector('#empty').hidden = count !== 0;
}
search.oninput = () => { filter(); document.querySelector('nav').scrollTop = 0; window.scrollTo(0, 0); };
full.onchange = () => document.body.classList.toggle('full', full.checked);
full.onchange();
filter();
"""


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stable", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    page = render(*load(args.stable))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(page, encoding="utf8")
