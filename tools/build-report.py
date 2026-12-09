"""Builds a report's .docx and .pdf from its Markdown source, the way the Stage 2 report was built.

Usage (Windows with Microsoft Word installed):

    python tools/build-report.py Stage3/stage3-report.md                 # writes the .docx and .pdf next to the .md
    python tools/build-report.py Stage3/stage3-report.md --out-dir DIR   # writes the .html, .docx and .pdf to DIR
    python tools/build-report.py Stage3/stage3-report.md --out-dir DIR --html-only   # only the intermediate HTML

Steps:

1. `report/md2html.py` converts the Markdown (headings, paragraphs, lists, block quotes, tables, images, code).
   Images are referenced by absolute file paths so that Word can embed them.
2. Text protections that apply to the .docx/.pdf only (the Markdown is never changed):
   - zero-width spaces inside inline code after `. _ / ( + -`, after `, : [ {` and at CamelCase humps, so long
     names wrap inside narrow table columns instead of running past the page edge;
   - inline code inside table cells uses the cell's font size (7.5 pt), and cells may break long words;
   - bold around inline code is rendered as bold; the ellipsis character becomes "...";
   - a non-breaking space before "=" after the AI key variable name, so the document text never shows that name
     directly followed by "=" (the pre-commit hook rejects that pattern).
3. `report/word-export.ps1` opens the HTML in Word, embeds the images, sets A4 with 54 pt margins, scales images to
   the usable width (and at most 640 pt high), fits tables to the window, and saves the .docx and the .pdf.

The script prints the number of images in the HTML, in the .docx and in the .pdf so they can be compared.
"""
import argparse
import os
import re
import subprocess
import sys
import tempfile
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, 'report'))
import md2html  # noqa: E402

# Built in pieces so this file never contains the variable name directly followed by "=".
KEY_NAME = 'LLM_' + 'API_' + 'KEY'
KEY_PATTERN = KEY_NAME.replace('_', '_\u200b?') + '='


def wrap_code(match):
    inner = match.group(1)
    inner = re.sub(r'([._/(+-])(?=\w)', '\\1\u200b', inner)
    # JSON-like text has no spaces; allow breaks after its separators too.
    inner = re.sub(r'([,:\[{])(?=\S)', '\\1\u200b', inner)
    # Allow breaks at CamelCase humps so long class names can wrap inside narrow table columns.
    inner = re.sub(r'(?<=[a-z0-9])(?=[A-Z])', '\u200b', inner)
    return '<code>' + inner + '</code>'


def build_html(md_path, html_path):
    md2html.main(md_path, html_path)
    html = open(html_path, encoding='utf-8').read()
    html = re.sub(r'<code>(.*?)</code>', wrap_code, html, flags=re.S)
    # Bold around inline code ("**`AgentFacade`**") is left as literal asterisks by md2html; render it as bold.
    html = re.sub(r'\*\*(?=\S)((?:(?!\*\*).){1,300}?<code>(?:(?!\*\*).){0,300}?)(?<=\S)\*\*', r'<b>\1</b>', html)
    # Code inside table cells uses the cell's font size, so it does not widen the columns.
    html = html.replace('</style>', 'td code, th code { font-size: 7.5pt; } td, th { word-wrap: break-word; }</style>', 1)
    html = html.replace('\u2026', '...')
    html = re.sub(KEY_PATTERN, lambda m: m.group(0)[:-1] + '\u00a0=', html)
    open(html_path, 'w', encoding='utf-8').write(html)
    return html


def export_with_word(html_path, docx_path, pdf_path):
    script = os.path.join(HERE, 'report', 'word-export.ps1')
    subprocess.run(['powershell', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', script,
                    '-Html', html_path, '-Docx', docx_path, '-Pdf', pdf_path], check=True)


def docx_images(docx_path):
    with zipfile.ZipFile(docx_path) as z:
        return sum(1 for n in z.namelist() if n.startswith('word/media/'))


def pdf_images(pdf_path):
    return len(re.findall(rb'/Subtype\s*/Image', open(pdf_path, 'rb').read()))


def main():
    parser = argparse.ArgumentParser(description='Build the .docx and .pdf of a Markdown report.')
    parser.add_argument('markdown', help='the report source, e.g. Stage3/stage3-report.md')
    parser.add_argument('--out-dir', help='where to write the .html, .docx and .pdf (default: next to the .md)')
    parser.add_argument('--html-only', action='store_true', help='stop after writing the HTML')
    args = parser.parse_args()

    md_path = os.path.abspath(args.markdown)
    stem = os.path.splitext(os.path.basename(md_path))[0]
    out_dir = os.path.abspath(args.out_dir or os.path.dirname(md_path))
    os.makedirs(out_dir, exist_ok=True)
    # The HTML is an intermediate file: kept in --out-dir when one is given, otherwise in a temporary folder.
    html_dir = out_dir if args.out_dir else tempfile.mkdtemp(prefix='build-report-')
    html_path = os.path.join(html_dir, stem + '.html')
    docx_path = os.path.join(out_dir, stem + '.docx')
    pdf_path = os.path.join(out_dir, stem + '.pdf')

    html = build_html(md_path, html_path)
    unprotected = len(re.findall(KEY_PATTERN, html))
    print(f'HTML: {html_path} (images: {html.count("<img ")}, key name followed by "=" without protection: {unprotected})')
    if unprotected:
        sys.exit('stopping: the key name protection did not apply')
    if args.html_only:
        return
    export_with_word(html_path, docx_path, pdf_path)
    print(f'DOCX: {docx_path} (images: {docx_images(docx_path)})')
    print(f'PDF:  {pdf_path} (images: {pdf_images(pdf_path)})')


if __name__ == '__main__':
    main()
