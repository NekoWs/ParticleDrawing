"""Offline check of repository links in Git-tracked Markdown."""

from html import unescape
from pathlib import Path
import posixpath
import re
import subprocess
from urllib.parse import unquote, urlsplit


# Match destinations, not labels: a linked badge contains two destinations.
LINK = re.compile(
    r'\]\(\s*(<[^>]+>|(?:[^\s()<>]|\([^()\s]*\))+)'
    r'''(?:\s+(?:"[^"]*"|'[^']*'|\([^)]*\)))?\s*\)'''
)
REFERENCE = re.compile(r'^ {0,3}\[[^]]+\]:\s*(<[^>]+>|\S+)')
ANCHOR = re.compile(r'''<a\s+(?:id|name)=["']([^"']+)["']''', re.I)
BLOB = re.compile(r'(?i:/NekoWs/ParticleDrawing)/blob/master/(.+)')


def markdown_lines(text):
    fence = None
    in_comment = False
    for number, line in enumerate(text.splitlines(), 1):
        if in_comment:
            if '-->' not in line:
                continue
            line = line.partition('-->')[2]
            in_comment = False
        line = re.sub(r'^(?: {0,3}> ?)+', '', line)
        marker = re.match(r' {0,3}(`{3,}|~{3,})(.*)', line)
        if fence:
            if marker and marker[1].startswith(fence) and not marker[2].strip():
                fence = None
        elif marker:
            fence = marker[1]
        else:
            line = re.sub(r'<!--.*?-->', '', line)
            if '<!--' in line and '<!--' in re.sub(r'(`+).*?\1', '', line):
                line = line.partition('<!--')[0]
                in_comment = True
            yield number, line


def parse(text):
    headings, aliases, links = set(), set(), []
    for number, line in markdown_lines(text):
        heading = re.match(r' {0,3}#{1,6}\s+(.+)', line)
        if heading:
            # Keep link labels and inline code text, not their markup.
            title = LINK.sub('', heading[1])
            title = re.sub(r'<[^>]*>|\s+#+\s*$', '', title).strip()
            base = re.sub(r'[^\w -]', '', unescape(title).lower()).replace(' ', '-')
            slug = base
            suffix = 0
            while slug in headings:
                suffix += 1
                slug = f'{base}-{suffix}'
            headings.add(slug)

        line = re.sub(r'(`+).*?\1', '', line)
        aliases.update(ANCHOR.findall(line))
        for pattern in (LINK, REFERENCE):
            for match in pattern.finditer(line):
                links.append((number, match[1].strip('<>')))
    return headings | aliases, links


def local_target(source, href):
    url = urlsplit(href)
    path = unquote(url.path)
    if url.scheme or url.netloc:
        blob = BLOB.fullmatch(path)
        if url.netloc.lower() != 'github.com' or not blob:
            return None
        path = blob[1]
    elif path.startswith('/'):
        path = path.lstrip('/')
    elif path:
        path = posixpath.join(posixpath.dirname(source), path)
    else:
        path = source
    return posixpath.normpath(path), unquote(url.fragment)


def check_links(documents, files):
    # Compare Git paths as strings even on a case-insensitive workstation.
    parsed = {name: parse(text) for name, text in documents.items()}
    errors = []
    checked = 0
    for source, (_, links) in parsed.items():
        for number, href in links:
            location = f'{source}:{number}'
            try:
                target = local_target(source, href)
            except ValueError:
                errors.append(f'{location}: invalid URL: {href}')
                continue
            if target is None:
                continue
            checked += 1
            path, fragment = target
            if path not in files and path != '.' and not any(p.startswith(path + '/') for p in files):
                errors.append(f'{location}: missing or untracked path: {href}')
            elif fragment and path in parsed and fragment not in parsed[path][0]:
                errors.append(f'{location}: missing anchor: {href}')
    return checked, errors


def main():
    root = Path(__file__).resolve().parents[2]
    tracked = subprocess.check_output(['git', 'ls-files', '-z'], cwd=root).decode('utf-8')
    files = set(tracked.split('\0')) - {''}
    documents = {
        name: (root / name).read_text(encoding='utf-8-sig')
        for name in sorted(files)
        if name.lower().endswith(('.md', '.markdown')) and not (root / name).is_symlink()
    }
    checked, errors = check_links(documents, files)
    for error in errors:
        print(error)
    print(f'Checked {checked} repository links in {len(documents)} Markdown files: {len(errors)} errors.')
    return int(bool(errors))


if __name__ == '__main__':
    raise SystemExit(main())
