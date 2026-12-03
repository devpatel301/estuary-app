"""Writes app/src/main/assets/licenses.json: the open-source libraries in the app and their
licence texts, for the Open-source licences screen. Run it before a release (from the repository
root, with cargo on PATH): python tools/gen_licenses.py

Rust: every crate linked into the Android build of estuary-core (normal dependencies, for
aarch64-linux-android), with the licence/notice files it ships (identical texts stored once).
Android: the libraries the app declares (their own dependencies are AndroidX and Kotlin libraries
under the same Apache-2.0 licence).
"""
import hashlib
import json
import os
import re
import subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'licenses.json')
LICENSE_FILE = re.compile(r'^(licen[cs]e|copying|notice|copyright)', re.I)

ANDROID = [
    ('AndroidX (Activity, Annotation, Biometric, Browser, CameraX, Compose, Core, Emoji2, Fragment, Lifecycle, Media3, Navigation 3)', 'Apache-2.0', 'https://developer.android.com/jetpack/androidx'),
    ('Kotlin standard library and kotlinx.coroutines', 'Apache-2.0', 'https://github.com/Kotlin/kotlinx.coroutines'),
    ('Coil', 'Apache-2.0', 'https://github.com/coil-kt/coil'),
    ('ZXing', 'Apache-2.0', 'https://github.com/zxing/zxing'),
    ('JNA (Java Native Access)', 'Apache-2.0 OR LGPL-2.1-or-later (used under Apache-2.0)', 'https://github.com/java-native-access/jna'),
    ('rustls-platform-verifier (Android part)', 'MIT OR Apache-2.0', 'https://github.com/rustls/rustls-platform-verifier'),
    ('Material Color Utilities (materialkolor)', 'Apache-2.0', 'https://github.com/jordond/MaterialKolor'),
]


MIT = """MIT License

Copyright (c) {authors}

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and
associated documentation files (the "Software"), to deal in the Software without restriction,
including without limitation the rights to use, copy, modify, merge, publish, distribute,
sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or
substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT
NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT
OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."""


def cargo_metadata():
    out = subprocess.run(
        ['cargo', 'metadata', '--format-version', '1', '--filter-platform', 'aarch64-linux-android',
         '--manifest-path', os.path.join(ROOT, 'core', 'Cargo.toml')],
        check=True, capture_output=True, text=True, encoding='utf-8',
    ).stdout
    return json.loads(out)


def shipped_packages(meta):
    """Packages reachable from estuary-core through normal (not dev or build) dependencies, other
    than our own (the workspace's crates)."""
    nodes = {n['id']: n for n in meta['resolve']['nodes']}
    root = next(p['id'] for p in meta['packages'] if p['name'] == 'estuary-core')
    seen, todo = set(), [root]
    while todo:
        current = todo.pop()
        if current in seen:
            continue
        seen.add(current)
        for dep in nodes[current]['deps']:
            if any(k['kind'] is None for k in dep['dep_kinds']):
                todo.append(dep['pkg'])
    ours = set(meta['workspace_members'])
    return [p for p in meta['packages'] if p['id'] in seen and p['id'] not in ours]


def main():
    meta = cargo_metadata()
    texts, libraries = {}, []

    def keep(text):
        text = text.replace('\r\n', '\n').strip()
        key = hashlib.sha1(text.encode('utf-8')).hexdigest()[:12]
        texts.setdefault(key, text)
        return key

    apache = None
    for package in sorted(shipped_packages(meta), key=lambda p: p['name']):
        folder = os.path.dirname(package['manifest_path'])
        refs = []
        for name in sorted(os.listdir(folder)):
            path = os.path.join(folder, name)
            if os.path.isfile(path) and LICENSE_FILE.match(name):
                with open(path, encoding='utf-8', errors='replace') as f:
                    text = f.read()
                refs.append(keep(text))
                if apache is None and 'Apache License' in text and 'Version 2.0' in text and len(text) > 9000:
                    apache = refs[-1]
        libraries.append({
            'name': package['name'],
            'version': package['version'],
            'license': package.get('license') or 'see text',
            'url': package.get('repository') or package.get('homepage') or '',
            'texts': refs,
            'kind': 'rust',
        })
    # Crates that don't ship their licence file: the standard text of the licence they name.
    mpl = next((k for k, t in texts.items() if 'Mozilla Public License Version 2.0' in t and len(t) > 9000), None)
    for library, package in zip(libraries, sorted(shipped_packages(meta), key=lambda p: p['name'])):
        if library['texts']:
            continue
        spdx = library['license']
        if 'MIT' in spdx:
            authors = ', '.join(package.get('authors') or []) or f"the {package['name']} authors"
            library['texts'].append(keep(MIT.format(authors=authors)))
        if 'Apache-2.0' in spdx and apache:
            library['texts'].append(apache)
        if 'MPL-2.0' in spdx and mpl:
            library['texts'].append(mpl)
    for name, licence, url in ANDROID:
        libraries.append({'name': name, 'version': '', 'license': licence, 'url': url,
                          'texts': [apache] if apache else [], 'kind': 'android'})
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, 'w', encoding='utf-8', newline='\n') as f:
        json.dump({'libraries': libraries, 'texts': texts}, f, ensure_ascii=False, separators=(',', ':'))
    missing = [f"{l['name']} ({l['license']})" for l in libraries if not l['texts']]
    print(f"{len(libraries)} libraries, {len(texts)} distinct texts, {os.path.getsize(OUT) // 1024} KiB -> {OUT}")
    if missing:
        print('no licence file shipped (licence named in Cargo.toml only):', ', '.join(missing))


if __name__ == '__main__':
    main()
