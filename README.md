# Estuary

An Android messaging app that shows Matrix and WhatsApp chats in one unified inbox. Matrix
connects to any homeserver you choose; WhatsApp connects directly from the device as a linked
device. There are no bridges and no hosted service.

- **UI:** Kotlin + Jetpack Compose (Material 3), in `app/`.
- **Core:** one Rust crate that owns all networking, storage and business logic, in `core/`.
- **Bridge:** [UniFFI](https://mozilla.github.io/uniffi-rs/) generates the Kotlin bindings from the
  Rust core at build time. The core exposes its own small unified API (no `matrix-sdk-ffi`).

> **Status: milestone 3 (WhatsApp).** Several accounts on several networks: Matrix (OAuth or
> password) and WhatsApp (linked as a device with a pairing code or QR code). Chats from all
> accounts in one list, text messaging, WhatsApp messages stored locally, and conversation
> notifications that can float as Android bubbles while the app runs. See
> [Known limitations](#known-limitations).

## Repository layout

```
Cargo.toml              Cargo workspace (all Rust dependency versions pinned here)
Cargo.lock              committed; release builds use --locked
rust-toolchain.toml     pinned Rust toolchain + Android targets (rustup installs them)
core/                   estuary-core: the Rust core (cdylib libestuary_core.so)
  uniffi.toml           Kotlin binding settings (package com.example.estuary.core)
  src/api/              the UniFFI surface: the only API Kotlin sees
    mod.rs              EstuaryCore, CoreConfig, accounts/chats streams, start chat, invites
    types.rs            unified types (Account, ChatSummary, TimelineItem, …) and listener traits
    matrix_login.rs     MatrixLogin: password and OAuth sign-in
    whatsapp_link.rs    WhatsAppLink: linking by pairing code or QR code
    timeline.rs         ChatTimeline: subscribe, paginate, send, mark read
  src/accounts.rs       the account registry: every account of every network, one directory each
  src/networks/         the Network / NetworkTimeline traits, one module per network
    matrix/             matrix-sdk + matrix-sdk-ui backend (login, session, room list, timeline)
    whatsapp/           whatsapp-rust backend (session, events, message store, history, timeline)
  src/store.rs          app-owned SQLite (migrations, async access)
  src/runtime.rs        the single shared Tokio runtime
  src/secrets.rs        key derivation and sealed (encrypted) files
  src/platform.rs       Android JNI hook for TLS certificate verification
  src/logging.rs        tracing → logcat
uniffi-bindgen/         host tool that generates Kotlin from the built .so (same UniFFI version)
buildSrc/               Gradle task classes that run cargo-ndk and uniffi-bindgen
app/src/main/java/com/example/estuary/
  core/                 CoreHolder (creates/starts the core), Flow adapters, Keystore key, OAuth config
  notifications/        conversation notifications, shortcuts and bubbles (in-process until M5)
  BubbleActivity.kt     one chat inside an Android bubble
  ui/accounts/          welcome / add account (choose a network)
  ui/login/             Matrix: server → OAuth (Custom Tab) and/or password
  ui/whatsapp/          WhatsApp linking: pairing code (default) or QR code
  ui/inbox/             chat list, invitations, network filters, "New chat"
  ui/timeline/          chat bubbles, composer, "open as bubble"
  ui/settings/          accounts (add, relink, sign out), diagnostics
  ui/navigation/        Navigation 3 back stacks (onboarding, main), adaptive list-detail layout
```

## Prerequisites

| Tool | Version | Notes |
|---|---|---|
| Android Studio / Android SDK | SDK Platform 37 | `local.properties` → `sdk.dir` (Studio writes it) |
| Android NDK | **27.1.12297006** | SDK Manager → SDK Tools → NDK (Side by side). Set in `gradle/libs.versions.toml` (`ndk`) |
| JDK | 25 | Gradle daemon toolchain (`gradle/gradle-daemon-jvm.properties`) |
| rustup | any recent | <https://rustup.rs>. The toolchain itself is pinned by `rust-toolchain.toml` |
| Rust | **1.100.0** | Installed automatically on first `cargo` run, with the Android targets |
| cargo-ndk | **4.1.2** | `cargo install cargo-ndk --version 4.1.2 --locked` |

Windows builds also need the MSVC C++ build tools, because rustup's Windows toolchain uses them to
link host tools. On Windows on ARM, the NDK's x86-64 clang runs under emulation; that works fine.

The Matrix homeserver must support **native sliding sync** (MSC4186), which current Synapse and
matrix.org do. Sign-in rejects servers that don't.

## Building

From the repository root:

```sh
./gradlew assembleDebug        # debug APK → app/build/outputs/apk/debug/
./gradlew installDebug         # build and install on the connected device
```

In Android Studio, just press **Run**. The Rust core is compiled as part of the normal build.

The first build compiles matrix-sdk, aws-lc (TLS crypto) and SQLite from source: roughly
5–10 minutes per ABI. After that, a Kotlin-only change takes well under a minute, and a change in
`core/` only recompiles and relinks our crate.

Release artifacts:

```sh
./gradlew bundleRelease        # Play Store App Bundle → app/build/outputs/bundle/release/
./gradlew assembleRelease      # APK → app/build/outputs/apk/release/
```

Release builds are signed when `keystore.properties` exists at the repo root (copy
`keystore.properties.example`; the real file is git-ignored). Without it, they are unsigned.

### How the Rust build is wired into Gradle

For every variant (`debug`, `release`), `app/build.gradle.kts` registers two tasks. The task
classes live in `buildSrc/`:

1. **`cargoNdkBuild<Variant>`** runs
   `cargo ndk -t <abi>… -P <minSdk> -o <dir> build -p estuary-core --profile <dev|release>`
   and registers `<dir>` as a generated `jniLibs` source.
2. **`uniffiBindgen<Variant>`** runs the workspace's own `uniffi-bindgen` in library mode against
   the `.so` from step 1 and registers the generated `estuary_core.kt` as a Kotlin source. Because
   the bindings come from the very library that ships in the APK, they cannot drift from it.

The cargo task gives cargo the same environment however Gradle was started: it removes the
`MSYSTEM`/`CYGWIN` variables of Git Bash, which otherwise make cargo-ndk rewrite paths and force a
full rebuild of the C libraries whenever you switch between the terminal and Android Studio.
For the same reason, **build the core through Gradle** (e.g. `./gradlew :app:cargoNdkBuildDebug`)
rather than running `cargo ndk` by hand from Git Bash.

| Variant | Cargo profile | Notes |
|---|---|---|
| debug | `dev` | Our crate is unoptimised for debugging. Dependencies are built at `opt-level=2`, so crypto and sync stay usable on a phone |
| release | `release` | Fat LTO, `codegen-units=1`, `--locked` |

AGP strips debug symbols from the `.so` files before packaging, using the NDK set in `ndkVersion`.

### Build knobs (Gradle properties)

| Property | Effect |
|---|---|
| `-Pestuary.abis=arm64-v8a` | Build only these ABIs (comma-separated subset of `arm64-v8a,armeabi-v7a,x86_64`) |
| `estuary.cargo=/path/to/cargo` | Use this cargo. By default the build looks in `$CARGO_HOME/bin`, then `~/.cargo/bin`, then `PATH` |

By default, all three ABIs are built. When Android Studio deploys to a device, it tells Gradle the
device's ABI, and only that one is compiled.

Put persistent settings in `~/.gradle/gradle.properties`, not in the repo.

### 16 KB page size

Google Play requires 16 KB-aligned native libraries for apps targeting Android 15+. With NDK r27,
cargo-ndk adds `-Wl,-z,max-page-size=16384` for 64-bit targets. To verify:

```sh
$NDK/toolchains/llvm/prebuilt/<host>/bin/llvm-readelf -lW libestuary_core.so | grep LOAD   # Align 0x4000
```

## How it works

### Accounts

Every account (any network) has a random local id and its own directory,
`noBackupFilesDir/core/accounts/<id>/`, with an `account.json` naming the network. A directory
without it is an abandoned sign-in and is deleted at startup. Chats carry their account id
(`ChatRef.account_id`), so the same room joined from two accounts is two chats. Signing in to an
account that is already present replaces the older session. Adding a network means implementing
`accounts::Backend` (restore) and `networks::Network` (a live account).

The single Matrix account of milestone 2 (`core/matrix/`) is moved into this layout on first start,
keeping its session and keys.

### Storage and secrets

- All core data lives in the app's `noBackupFilesDir`: end-to-end encryption state must never be
  restored onto another device from a backup.
- Kotlin generates a random 256-bit master key once and stores it wrapped by a non-exportable
  Android Keystore key (`core/StorePassphrase.kt`). The core derives separate keys from it with
  HKDF-SHA256:
  - matrix-sdk's SQLite stores (state, crypto, event cache) are encrypted with one;
  - the saved session (access/refresh tokens) is sealed with XChaCha20-Poly1305 using another,
    because matrix-sdk keeps custom store values unencrypted.
- If the Keystore key is lost, the stores can't be opened; the core discards them and the user
  signs in again.
- **WhatsApp's stores are not encrypted by the app**, only by Android's file-based encryption and
  the app sandbox: whatsapp-rust's session store (`whatsapp.db`, Signal keys) has no encryption
  option without SQLCipher, and our message store (`messages.db`) follows suit for now.

### TLS

matrix-sdk 0.20 uses rustls (aws-lc-rs) only. Certificates are checked against Android's own trust
store through `rustls-platform-verifier`, which calls into the JVM:

- `NativePlatform.initialize(context)` (Kotlin) → `platform.rs` (Rust, via JNI) runs once before the
  core is created.
- Its Kotlin half is the `org.rustls:rustls-platform-verifier` AAR from the rustls project's Maven
  repository (`settings.gradle.kts`, restricted to that group). Its version must equal the
  `rustls-platform-verifier-android` crate in `Cargo.lock`; the build fails with a clear message if
  they differ.

### Matrix sign-in

- **Discovery:** the server name or URL is resolved via `.well-known`; native sliding sync and the
  available sign-in methods (password, OAuth) are detected.
- **OAuth (Matrix Authentication Service):** Estuary registers dynamically and opens the server's
  sign-in page in a Custom Tab. The browser redirects to `com.example.estuary:/oauth/callback`,
  which `MainActivity` (`singleTask`) hands to the waiting login flow. The client identity is in
  `core/OAuthClient.kt`. MAS requires the redirect scheme to be the reverse-DNS of `client_uri`;
  `https://estuary.example.com` is a **placeholder to replace with a domain we control before
  release**.
- **Sessions** are saved (encrypted) after sign-in and every token refresh, restored at startup
  without network access, and deleted on sign-out or when the server revokes them.

### WhatsApp

- **Linking:** whatsapp-rust connects as a linked device ("Chrome (Android)" in the phone's list).
  The default is a pairing code: the user types their number, Estuary shows an 8-character code,
  and they enter it in WhatsApp (it also shows a notification). A QR code is offered for linking
  from a second device.
- **Messages are ours to keep.** whatsapp-rust stores only session and crypto state, so chats,
  messages and names live in `messages.db`. Messages are unique by chat, sender and id. Media
  messages keep the encoded message (media key, direct path, hashes) for downloading later;
  WhatsApp's download URLs expire, these don't.
- **One person, one chat.** WhatsApp addresses people by phone number (`@s.whatsapp.net`) or by
  LID (`@lid`). Every form we see maps to one stable identity id (the phone number when known), and
  identities found to be the same person are merged.
- **History sync** after linking arrives in chunks over minutes. It is imported on its own task
  (decoded on the blocking pool, one transaction per chunk), so live messages never wait, and the
  chat list is rebuilt once per burst of writes.
- **Undecryptable messages** are stored as "Waiting for this message" and replaced when WhatsApp's
  retry delivers them.
- **Unlinking:** if the phone removes the device (or WhatsApp logs it out), the session's keys are
  deleted, nothing is retried, and the account shows as unlinked with a Relink action; its chats are
  kept. Relinking a different number starts with an empty store.
- **Presence:** Estuary sets itself unavailable after connecting, so running in the background
  neither shows the user online nor silences notifications on the phone.
- **TLS:** WhatsApp's WebSocket uses rustls with the compiled-in Mozilla roots (webpki-roots); its
  HTTP (version check, media) goes through reqwest with the Android trust store, like Matrix.
  Both rustls crypto backends are linked, so the core installs aws-lc-rs as the process default.

### API conventions

Keep new APIs consistent with these.

- **One object, one runtime.** Kotlin creates a single `EstuaryCore`. All async work runs on the
  one Tokio runtime in `runtime.rs`; exported `async fn`s wrap their body in `runtime::run(...)`,
  so cancelling the Kotlin coroutine aborts the Rust task. (UniFFI's `async_runtime = "tokio"` is
  deliberately not used: it would run futures on a second, private runtime.)
- **Networks behind traits.** `networks::Network` (chat list, open timeline, start chat, invites)
  and `NetworkTimeline` (subscribe, paginate, send, mark read). The API layer routes by network
  and only ever exposes the unified types from `api/types.rs`.
- **Streams are push-based.** Kotlin passes a listener (a `#[uniffi::export(foreign)]` trait) and
  gets back a `TaskHandle`. `core/CoreFlows.kt` wraps that pair in a `callbackFlow`. Chat lists
  arrive as full snapshots; timelines as diffs (`TimelineDiff`) applied in Kotlin.
- **Data, not text.** State changes, media kinds etc. cross the FFI as enums; Kotlin turns them
  into localised strings.
- **Errors** are variants of `CoreError` (thiserror) carrying context strings. Kotlin sees a sealed
  `CoreException`; `userMessage()` gives a presentable string.
- **Bounded resources.** The runtime is capped at 4 worker threads; each account's chat list holds
  at most 500 chats; SQLite page caches are 2 MB. Android 17 enforces per-app memory limits.
- **Logs.** No message content, keys or tokens are logged. whatsapp-rust logs through `log`
  (bridged into tracing) and stays at WARN: its debug output contains phone numbers and names.

## Working on the Rust core

```sh
cargo test -p estuary-core                       # unit tests on the host
cargo clippy -p estuary-core --all-targets -- -D warnings
cargo fmt --all
adb logcat -s estuary-core                       # the core's logs on a device
```

## Pinned dependencies

Rust (exact versions in `Cargo.toml`; supporting crates are pinned to the versions matrix-sdk
already resolves, so nothing is compiled twice):

| Crate | Version | License |
|---|---|---|
| matrix-sdk, matrix-sdk-ui | 0.20.0 | Apache-2.0 |
| whatsapp-rust, whatsapp-rust-sqlite-storage (+ wacore, waproto, tokio transport) | 0.7.0 | MIT |
| diesel, diesel_migrations (via the WhatsApp store) | 2.4.0 | MIT OR Apache-2.0 |
| buffa (WhatsApp protobuf runtime, transitive) | 0.9.2 | Apache-2.0 |
| ring (WhatsApp WebSocket TLS, transitive) | 0.17.14 | Apache-2.0 AND ISC |
| webpki-roots (transitive) | 1.0.12 | CDLA-Permissive-2.0 |
| rusqlite | 0.41.1 | MIT |
| reqwest / rustls | 0.13.5 / 0.23.46 | MIT OR Apache-2.0 / Apache-2.0 OR ISC OR MIT |
| chrono / qrcode / getrandom | 0.4.45 / 0.15.0 / 0.4.3 | MIT OR Apache-2.0 |
| uniffi | 0.33.0 | MPL-2.0 |
| tokio | 1.54.1 | MIT |
| rustls-platform-verifier (+ `-android` 0.2.0) | 0.7.1 | MIT OR Apache-2.0 |
| jni | 0.22.4 | MIT OR Apache-2.0 |
| chacha20poly1305 / hkdf / sha2 / zeroize | 0.11.0 / 0.13.0 / 0.11.2 / 1.9.2 | MIT OR Apache-2.0 |
| serde / serde_json / futures-util / async-trait / thiserror | 1.0.229 / 1.0.154 / 0.3.34 / 0.1.92 / 2.0.21 | MIT OR Apache-2.0 |
| tracing / tracing-subscriber / paranoid-android | 0.1.44 / 0.3.23 / 0.2.2 | MIT |
| cargo-ndk (tool) | 4.1.2 | Apache-2.0 OR MIT |

whatsapp-rust is used with `default-features = false`: its default `simd` feature needs nightly
Rust, and its bundled SQLite would be a second copy next to matrix-sdk's (Cargo allows one). With
the feature off, its store shares matrix-sdk's SQLite through diesel 2.4. rusqlite stays at the
version matrix-sdk-sqlite uses for the same reason.

Android (exact versions in `gradle/libs.versions.toml`):

| Library | Version | License |
|---|---|---|
| JNA (AAR) | 5.19.1 | Apache-2.0 / LGPL-2.1 (used under Apache-2.0) |
| org.rustls:rustls-platform-verifier | 0.2.0 | MIT OR Apache-2.0 |
| Navigation 3 | 1.2.2 | Apache-2.0 |
| Material 3 adaptive (navigation3) | 1.3.0 | Apache-2.0 |
| AndroidX Lifecycle (incl. viewmodel-navigation3) | 2.11.1 | Apache-2.0 |
| AndroidX Browser (Custom Tabs) | 1.10.0 | Apache-2.0 |
| Compose BOM | 2026.02.01 | Apache-2.0 |
| kotlinx-coroutines | 1.11.0 | Apache-2.0 |

Compose BOM 2026.11.x (Compose 1.13) needs compileSdk 37.1; install SDK Platform 37.1 before
bumping it.

## Known limitations

- **WhatsApp is an unofficial client.** WhatsApp may restrict accounts that use one; the link
  screen says so.
- **Matrix encrypted history** shows "Waiting for this message" until session verification / key
  backup (milestone 7). New messages in encrypted chats work.
- **WhatsApp history** is what the phone sends at linking (recent chats, up to 200 messages per
  chat); older history on demand is milestone 7.
- **Media** shows as placeholders; replies, reactions, receipts and typing are milestone 6.
- **Notifications and bubbles** only work while the app process is alive, and show the latest
  message only; the foreground service (milestone 5) keeps sync running and posts per message.
- **Chat lists** are capped at 500 chats per account until the inbox index (milestone 4).

## Troubleshooting

- **"doesn't support native sliding sync"** at sign-in: the homeserver lacks MSC4186; use a newer
  server.
- **`cargo not found at …` / `program not found`**: install rustup, or set `estuary.cargo` in
  `~/.gradle/gradle.properties`.
- **`Could not find an NDK`**: install NDK 27.1.12297006 with the SDK Manager, or change `ndk` in
  `gradle/libs.versions.toml` to a version you have installed.
- **`failed to run custom build command for aws-lc-sys`** (or other random build-script failures):
  usually two builds ran at once (e.g. Android Studio and `./gradlew`). Let one finish, then rebuild.
- **The C libraries recompile on every build**: you are mixing `cargo ndk` run by hand from Git
  Bash with Gradle builds; build through Gradle only.
- **`UniFFI API checksum mismatch` or `UnsatisfiedLinkError` at runtime**: the bindings and the
  `.so` came from different builds. Run `./gradlew clean` and rebuild.
- **TLS errors / `rustls-platform-verifier` version mismatch**: set `rustlsPlatformVerifier` in
  `gradle/libs.versions.toml` to the version the build error names.
- **Release build fails with "lock file needs to be updated"**: you changed `Cargo.toml`. Run
  `cargo update -w` (or any `cargo build`) and commit the new `Cargo.lock`.
