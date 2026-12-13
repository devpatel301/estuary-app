"""Writes android/src/main/assets/licenses.json: the open-source libraries in the app and their
licence texts, for the Open-source licences screen. Run it before a release (from the repository
root, with cargo on PATH): python tools/gen_licenses.py

Rust: every crate linked into the Android build of estuary-core (normal dependencies, for
aarch64-linux-android), with the licence/notice files it ships (identical texts stored once).
Android: the libraries the app declares and the ones they bring along (LiveKit's), each with its
licence text.
"""
import hashlib
import json
import os
import re
import subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, 'android', 'src', 'main', 'assets', 'licenses.json')
LICENSE_FILE = re.compile(r'^(licen[cs]e|copying|notice|copyright)', re.I)

# (name, licence, url, texts): texts are 'apache', ('mit', copyright holders),
# ('bsd3', copyright holders), ('bsd2', copyright holders) or ('notice', text).
ANDROID = [
    ('AndroidX (Activity, Annotation, Biometric, Browser, CameraX, Compose, Core, Emoji2, Fragment, Lifecycle, Media3, Navigation 3)', 'Apache-2.0', 'https://developer.android.com/jetpack/androidx', ['apache']),
    ('Kotlin standard library, kotlinx.coroutines and kotlinx.serialization', 'Apache-2.0', 'https://github.com/Kotlin/kotlinx.coroutines', ['apache']),
    ('Coil (with coil-gif)', 'Apache-2.0', 'https://github.com/coil-kt/coil', ['apache']),
    ('Lottie for Android (lottie, lottie-compose)', 'Apache-2.0', 'https://github.com/airbnb/lottie-android', ['apache']),
    ('Compose Rich Editor (richeditor-compose)', 'Apache-2.0', 'https://github.com/MohamedRejeb/compose-rich-editor', ['apache']),
    ('Ksoup (ksoup-html, ksoup-entities; for Compose Rich Editor)', 'Apache-2.0', 'https://github.com/MohamedRejeb/Ksoup', ['apache']),
    ('JetBrains Markdown (for Compose Rich Editor)', 'Apache-2.0', 'https://github.com/JetBrains/markdown', ['apache']),
    ('ZXing', 'Apache-2.0', 'https://github.com/zxing/zxing', ['apache']),
    ('JNA (Java Native Access)', 'Apache-2.0 OR LGPL-2.1-or-later (used under Apache-2.0)', 'https://github.com/java-native-access/jna', ['apache']),
    ('rustls-platform-verifier (Android part, a modified copy)', 'MIT OR Apache-2.0', 'https://github.com/rustls/rustls-platform-verifier', ['apache']),
    ('Material Color Utilities (materialkolor)', 'Apache-2.0', 'https://github.com/jordond/MaterialKolor', ['apache']),
    # Matrix push: Firebase Cloud Messaging and what it brings along, and UnifiedPush.
    ('Firebase Cloud Messaging (firebase-messaging, firebase-common, firebase-installations, firebase-datatransport, firebase-encoders)', 'Apache-2.0', 'https://github.com/firebase/firebase-android-sdk', ['apache']),
    ('Google Android DataTransport (transport-api, transport-backend-cct, transport-runtime)', 'Apache-2.0', 'https://github.com/firebase/firebase-android-sdk', ['apache']),
    ('Google Play services client libraries (play-services-basement, play-services-base, play-services-tasks, play-services-cloud-messaging, play-services-stats)', 'Android Software Development Kit License', 'https://developers.google.com/android/guides/overview', [('notice', 'The Google Play services client libraries are provided by Google under the Android Software Development Kit License Agreement (https://developer.android.com/studio/terms). They are used only for Firebase push, when Google Play services are on the phone.')]),
    # Maps: MapLibre Native and its parts; the map data is OpenStreetMap's (ODbL), tiles OpenFreeMap's.
    ('MapLibre Android (MapLibre Native)', 'BSD-2-Clause', 'https://github.com/maplibre/maplibre-native', [('bsd2', 'MapLibre contributors; 2014-2020 Mapbox')]),
    ('MapLibre Android gestures', 'BSD-2-Clause', 'https://github.com/maplibre/maplibre-gestures-android', [('bsd2', 'MapLibre contributors; Mapbox')]),
    ('MapLibre Java (GeoJSON and Turf)', 'Apache-2.0', 'https://github.com/maplibre/maplibre-java', ['apache']),
    ('Timber (used by MapLibre)', 'Apache-2.0', 'https://github.com/JakeWharton/timber', ['apache']),
    ('Map data and tiles', 'ODbL / OpenFreeMap', 'https://openfreemap.org', [('notice', 'Maps show data © OpenStreetMap contributors (https://www.openstreetmap.org/copyright), available under the Open Database License, in the OpenMapTiles schema (© OpenMapTiles, https://openmaptiles.org), with tiles and styles from OpenFreeMap (https://openfreemap.org).')]),
    ('UnifiedPush connector', 'Apache-2.0', 'https://codeberg.org/UnifiedPush/android-connector', ['apache']),
    ('Tink for Android (tink-android, for the UnifiedPush connector; includes a shaded copy of Protocol Buffers)', 'Apache-2.0', 'https://github.com/tink-crypto/tink-java', ['apache']),
    ('Gson (used by Tink)', 'Apache-2.0', 'https://github.com/google/gson', ['apache']),
    # Calls (MatrixRTC media) and what the LiveKit SDK brings along.
    ('LiveKit Android SDK (livekit-android, livekit-ffi-android)', 'Apache-2.0', 'https://github.com/livekit/client-sdk-android', ['apache']),
    ('WebRTC (webrtc-sdk build for LiveKit)', 'BSD-3-Clause', 'https://github.com/webrtc-sdk/webrtc', [('bsd3', 'The WebRTC project authors')]),
    ('audioswitch (davidliu fork of twilio/audioswitch)', 'Apache-2.0', 'https://github.com/davidliu/audioswitch', ['apache']),
    ('OkHttp and Okio', 'Apache-2.0', 'https://github.com/square/okhttp', ['apache']),
    ('Dagger', 'Apache-2.0', 'https://github.com/google/dagger', ['apache']),
    ('Protocol Buffers (protobuf-javalite)', 'BSD-3-Clause', 'https://github.com/protocolbuffers/protobuf', [('bsd3', 'Google Inc.')]),
    ('semver4j', 'MIT', 'https://github.com/vdurmont/semver4j', [('mit', 'Vincent DURMONT')]),
    ('JWTDecode.Android', 'MIT', 'https://github.com/auth0/JWTDecode.Android', [('mit', 'Auth0, Inc.')]),
    ('JAIN-SIP RI (android-jain-sip-ri)', 'Public domain', 'https://github.com/usnistgov/jsip', [('notice', 'This software was developed at the National Institute of Standards and Technology (NIST) by employees of the Federal Government in the course of their official duties. Pursuant to title 17 Section 105 of the United States Code this software is not subject to copyright protection and is in the public domain.')]),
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


BSD3 = """BSD 3-Clause License

Copyright (c) {authors}. All rights reserved.

Redistribution and use in source and binary forms, with or without modification, are permitted
provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this list of conditions
   and the following disclaimer.
2. Redistributions in binary form must reproduce the above copyright notice, this list of
   conditions and the following disclaimer in the documentation and/or other materials provided
   with the distribution.
3. Neither the name of the copyright holder nor the names of its contributors may be used to
   endorse or promote products derived from this software without specific prior written
   permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR
IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND
FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR
CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER
IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF
THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE."""


BSD2 = """BSD 2-Clause License

Copyright (c) {authors}. All rights reserved.

Redistribution and use in source and binary forms, with or without modification, are permitted
provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this list of conditions
   and the following disclaimer.
2. Redistributions in binary form must reproduce the above copyright notice, this list of
   conditions and the following disclaimer in the documentation and/or other materials provided
   with the distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR
IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND
FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR
CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER
IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF
THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE."""


def cargo_metadata():
    out = subprocess.run(
        ['cargo', 'metadata', '--format-version', '1', '--filter-platform', 'aarch64-linux-android',
         '--manifest-path', os.path.join(ROOT, 'rust', 'core', 'Cargo.toml')],
        # In the workspace, so rustup uses the toolchain rust/rust-toolchain.toml pins.
        cwd=os.path.join(ROOT, 'rust'),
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
    for name, licence, url, kinds in ANDROID:
        shown = []
        for kind in kinds:
            if kind == 'apache':
                if apache:
                    shown.append(apache)
            elif kind[0] == 'mit':
                shown.append(keep(MIT.format(authors=kind[1])))
            elif kind[0] == 'bsd3':
                shown.append(keep(BSD3.format(authors=kind[1])))
            elif kind[0] == 'bsd2':
                shown.append(keep(BSD2.format(authors=kind[1])))
            elif kind[0] == 'notice':
                shown.append(keep(kind[1]))
        libraries.append({'name': name, 'version': '', 'license': licence, 'url': url,
                          'texts': shown, 'kind': 'android'})
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, 'w', encoding='utf-8', newline='\n') as f:
        json.dump({'libraries': libraries, 'texts': texts}, f, ensure_ascii=False, separators=(',', ':'))
    missing = [f"{l['name']} ({l['license']})" for l in libraries if not l['texts']]
    print(f"{len(libraries)} libraries, {len(texts)} distinct texts, {os.path.getsize(OUT) // 1024} KiB -> {OUT}")
    if missing:
        print('no licence file shipped (licence named in Cargo.toml only):', ', '.join(missing))


if __name__ == '__main__':
    main()
