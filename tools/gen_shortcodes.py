"""Writes shared/src/commonMain/composeResources/files/emoji/shortcodes.tsv: the :shortcodes: the
composer suggests for emoji (":joy" → 😂), from GitHub's gemoji (MIT), at a pinned release. One
line per emoji: the emoji, a tab, its shortcodes separated by spaces. Run from the repository
root: python tools/gen_shortcodes.py
"""
import json
import os
import urllib.request

GEMOJI = 'v4.1.0'
URL = f'https://raw.githubusercontent.com/github/gemoji/{GEMOJI}/db/emoji.json'
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, 'shared', 'src', 'commonMain', 'composeResources', 'files', 'emoji', 'shortcodes.tsv')


def main():
    with urllib.request.urlopen(URL) as response:
        entries = json.loads(response.read().decode('utf-8'))
    lines = []
    for entry in entries:
        emoji, aliases = entry.get('emoji'), entry.get('aliases') or []
        if emoji and aliases:
            lines.append(emoji + '\t' + ' '.join(aliases))
    with open(OUT, 'w', encoding='utf-8', newline='\n') as f:
        f.write(f'# :shortcodes: from github/gemoji {GEMOJI} (MIT, Copyright (c) 2019 GitHub, Inc.)\n')
        f.write('\n'.join(lines) + '\n')
    print(f'{len(lines)} emoji -> {OUT} ({os.path.getsize(OUT) // 1024} KiB)')


if __name__ == '__main__':
    main()
