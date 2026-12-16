"""Minimal Markdown to HTML converter for the report (headings, paragraphs, lists, tables, images, code)."""
import html
import os
import re
import sys

CSS = """
body { font-family: Calibri, Arial, sans-serif; font-size: 10.5pt; line-height: 1.25; }
h1 { font-size: 20pt; color: #1f3864; }
h2 { font-size: 15pt; color: #1f3864; margin-top: 18pt; }
h3 { font-size: 12.5pt; color: #2f5496; margin-top: 12pt; }
h4 { font-size: 11pt; color: #2f5496; }
table { border-collapse: collapse; width: 100%; margin: 6pt 0; }
th, td { border: 1px solid #8c8c8c; padding: 2pt 4pt; font-size: 8pt; vertical-align: top; }
th { background: #dde4ee; }
code { font-family: Consolas, monospace; font-size: 9pt; }
pre { font-family: Consolas, monospace; font-size: 8.5pt; background: #f2f2f2; padding: 4pt; }
p.caption { font-size: 9pt; font-style: italic; text-align: center; margin-top: 2pt; }
"""


LONG_CODE = 24


def breakable(code):
    """Lets Word wrap a long identifier or path in a narrow table cell: a zero-width space after
    '/' and '.' and before each inner capital letter, only in code longer than LONG_CODE."""
    if len(code) <= LONG_CODE:
        return code
    return re.sub(r'(?<=[/.])|(?<=[a-z0-9])(?=[A-Z])', '\u200b', code)


def inline(text, wrap=False):
    # A link whose label is code ([`label`](target)): drop the backticks inside the label first, so
    # the code split below does not leave the Markdown brackets as visible text.
    text = re.sub(r'\[`([^`\]]+)`\]\(([^)\s]+)\)', lambda m: '[\x00' + m.group(1) + '\x00](' + m.group(2) + ')', text)
    parts = []
    pos = 0
    for m in re.finditer(r'(`+)(.+?)\1', text):
        parts.append(('t', text[pos:m.start()]))
        parts.append(('c', m.group(2).strip()))
        pos = m.end()
    parts.append(('t', text[pos:]))
    out = []
    for kind, value in parts:
        if kind == 'c':
            out.append('<code>' + html.escape(breakable(value) if wrap else value) + '</code>')
            continue
        v = html.escape(value, quote=False).replace('\\|', '|')
        v = re.sub(r'\[([^\]]+)\]\((https?://[^)\s]+)\)', r'<a href="\2">\1</a>', v)
        v = re.sub('\x00([^\x00]*)\x00', lambda m: '<code>' + (breakable(m.group(1)) if wrap else m.group(1)) + '</code>', v)
        v = re.sub(r'\[([^\]]+)\]\(([^)\s]+)\)', r'\1', v)
        v = re.sub(r'\*\*(.+?)\*\*', r'<b>\1</b>', v)
        v = re.sub(r'(?<![\w*])\*(?!\s)(.+?)(?<!\s)\*(?![\w*])', r'<i>\1</i>', v)
        v = v.replace('&lt;br&gt;', '<br>')
        out.append(v)
    return ''.join(out)


def split_row(line):
    line = line.strip().strip('|')
    cells, cur, i = [], '', 0
    in_code = False
    while i < len(line):
        ch = line[i]
        if ch == '\\' and i + 1 < len(line) and line[i + 1] == '|':
            cur += '\\|'
            i += 2
            continue
        if ch == '`':
            in_code = not in_code
        if ch == '|' and not in_code:
            cells.append(cur.strip())
            cur = ''
        else:
            cur += ch
        i += 1
    cells.append(cur.strip())
    return cells


def convert(md_text, base_dir):
    lines = md_text.split('\n')
    out = []
    i = 0
    para = []

    def flush():
        if para:
            out.append('<p>' + inline(' '.join(para)) + '</p>')
            para.clear()

    while i < len(lines):
        line = lines[i]
        s = line.strip()
        if s.startswith('```'):
            flush()
            i += 1
            code = []
            while i < len(lines) and not lines[i].strip().startswith('```'):
                code.append(lines[i])
                i += 1
            out.append('<pre>' + html.escape('\n'.join(code)) + '</pre>')
            i += 1
            continue
        if not s:
            flush()
            i += 1
            continue
        m = re.match(r'^(#{1,6})\s+(.*)$', s)
        if m:
            flush()
            level = len(m.group(1))
            out.append(f'<h{level}>{inline(m.group(2))}</h{level}>')
            i += 1
            continue
        if s == '---':
            flush()
            i += 1
            continue
        m = re.match(r'^!\[([^\]]*)\]\(([^)]+)\)$', s)
        if m:
            flush()
            path = os.path.abspath(os.path.join(base_dir, m.group(2)))
            out.append(f'<p style="text-align:center"><img src="file:///{path.replace(os.sep, "/")}" alt="{html.escape(m.group(1))}"></p>')
            out.append(f'<p class="caption">{inline(m.group(1))}</p>')
            i += 1
            continue
        if s.startswith('|'):
            flush()
            rows = []
            while i < len(lines) and lines[i].strip().startswith('|'):
                rows.append(lines[i])
                i += 1
            header = split_row(rows[0])
            body = [split_row(r) for r in rows[2:]] if len(rows) > 1 and re.match(r'^\|[\s:|-]+\|?$', rows[1].strip()) else [split_row(r) for r in rows[1:]]
            t = ['<table>', '<tr>' + ''.join(f'<th>{inline(c)}</th>' for c in header) + '</tr>']
            for r in body:
                t.append('<tr>' + ''.join(f'<td>{inline(c, wrap=True)}</td>' for c in r) + '</tr>')
            t.append('</table>')
            out.append('\n'.join(t))
            continue
        if s.startswith('>'):
            flush()
            quote, current = [], []
            while i < len(lines) and lines[i].strip().startswith('>'):
                text = lines[i].strip()[1:].strip()
                if text:
                    current.append(text)
                elif current:
                    quote.append(' '.join(current))
                    current = []
                i += 1
            if current:
                quote.append(' '.join(current))
            out.append('<blockquote>' + ''.join(f'<p>{inline(p)}</p>' for p in quote) + '</blockquote>')
            continue
        if s.startswith('>'):
            flush()
            quote, current = [], []
            while i < len(lines) and lines[i].strip().startswith('>'):
                text = lines[i].strip()[1:].strip()
                if text:
                    current.append(text)
                elif current:
                    quote.append(' '.join(current))
                    current = []
                i += 1
            if current:
                quote.append(' '.join(current))
            out.append('<blockquote>' + ''.join(f'<p>{inline(p)}</p>' for p in quote) + '</blockquote>')
            continue
        if re.match(r'^[-*]\s+', s) or re.match(r'^\d+\.\s+', s):
            flush()
            ordered = bool(re.match(r'^\d+\.\s+', s))
            tag = 'ol' if ordered else 'ul'
            items = []
            while i < len(lines):
                cur = lines[i].strip()
                mm = re.match(r'^(?:[-*]|\d+\.)\s+(.*)$', cur)
                if mm and (bool(re.match(r'^\d+\.', cur)) == ordered):
                    items.append(mm.group(1))
                elif cur and items and lines[i].startswith('  '):
                    items[-1] += ' ' + cur
                else:
                    break
                i += 1
            out.append(f'<{tag}>' + ''.join(f'<li>{inline(it)}</li>' for it in items) + f'</{tag}>')
            continue
        if s.startswith('<!--'):
            i += 1
            continue
        para.append(s)
        i += 1
    flush()
    return '\n'.join(out)


def main(md_path, html_path):
    base = os.path.dirname(os.path.abspath(md_path))
    body = convert(open(md_path, encoding='utf-8').read(), base)
    doc = ('<!DOCTYPE html><html><head><meta charset="utf-8"><title>stage2-report</title>'
           f'<style>{CSS}</style></head><body>{body}</body></html>')
    open(html_path, 'w', encoding='utf-8').write(doc)


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
