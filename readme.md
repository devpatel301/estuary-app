# Estuary

Estuary is an Android messaging app that shows Matrix and WhatsApp chats in one inbox. Matrix
connects to any homeserver you choose; WhatsApp connects directly from the phone as a linked
device. There are no bridges and no hosted service. The app is a Kotlin and Jetpack Compose UI
over a Rust core, which does the networking and storage.

> This readme covers only the basics. Everything else (the architecture, how each part works and
> the decisions behind it, pinned dependencies, known limitations, the roadmap and
> troubleshooting) is in [decisions.md](decisions.md). If you want to work on the code, start
> there.

## Status

Version 0.6.0 (version code 13), package `chat.estuary`, for arm64 phones with Android 12 or
later. The release notes of each version since 0.3.0 are in [changelog/](changelog/).

- Matrix accounts need a homeserver with native sliding sync (MSC4186), which current Synapse and
  matrix.org have. Sign-in rejects servers that don't.
- WhatsApp support is an unofficial client, and WhatsApp may restrict accounts that use one.

The rest is under [Known limitations](decisions.md#known-limitations).

## Features

- **Accounts:** several Matrix and WhatsApp accounts side by side. Matrix signs in with OAuth, a
  password or a QR code from another session; WhatsApp links as a device with a pairing code or
  a QR code.
- **One inbox** for all of them, with filters, your own chat lists (WhatsApp's lists, and private
  spaces on Matrix), Matrix spaces and WhatsApp communities, and search across chats and messages.
- **Messaging:** formatting as you type, photos, videos, files, voice messages (also as text,
  transcribed on the phone, at 1×, 1.5× or 2×), polls, reactions, replies, threads, mentions,
  edits, pins, stickers and WhatsApp sticker packs, custom emoji, locations with maps, contacts,
  scheduled messages, and translating messages with what the phone has.
- **Chats and groups:** chat info, members and roles, invite links, Matrix room permissions and
  WhatsApp group settings.
- **Calls (experimental):** Matrix calls that work with Element X and Element Call, and WhatsApp
  voice, video and group calls in Estuary, or handed to WhatsApp or the phone app.
- **Notifications** with direct reply and bubbles. Matrix can use push (Firebase or UnifiedPush);
  WhatsApp keeps a connection open in the background.
- **Privacy:** app lock, locked chats and screenshot blocking. Estuary sends nothing to its
  developers: no analytics, no ads, no tracking, no update checks.
- **Backup file:** your accounts, chats and settings in one file locked with a passphrase, to move
  to a new phone.

## Getting it

- **Google Play:** <https://play.google.com/store/apps/details?id=chat.estuary>
- **GitHub releases:** <https://github.com/estuary-chat/android/releases>, with the signed APK and
  its SHA-256 checksums.

Both are signed with the same key, so either can update the other. The APK doesn't update itself:
Estuary has no update checks of its own.

## Building

### Prerequisites

| Tool | Version | Notes |
|---|---|---|
| Android Studio / Android SDK | SDK Platform 37 | `local.properties` → `sdk.dir` (Studio writes it) |
| Android NDK | **27.1.12297006** | SDK Manager → SDK Tools → NDK (Side by side). Set in `gradle/libs.versions.toml` (`ndk`) |
| JDK | 25 | Gradle daemon toolchain (`gradle/gradle-daemon-jvm.properties`) |
| rustup | any recent | <https://rustup.rs>. The toolchain itself is pinned by `rust/rust-toolchain.toml` |
| Rust | **1.100.0** | Installed automatically on first `cargo` run, with the Android targets |
| cargo-ndk | **4.1.2** | `cargo install cargo-ndk --version 4.1.2 --locked` |

Windows builds also need the MSVC C++ build tools, because rustup's Windows toolchain uses them to
link host tools. On Windows on ARM, the NDK's x86-64 clang runs under emulation; that works fine.

### Debug build

From the repository root:

```sh
./gradlew :android:assembleDebug   # debug APK → android/build/outputs/apk/debug/
./gradlew :android:installDebug    # build and install on the connected device
```

In Android Studio, just press **Run**. The Rust core is compiled as part of the normal build.

The first build compiles matrix-sdk, aws-lc (TLS crypto) and SQLite from source: roughly
5–10 minutes per ABI. After that, a Kotlin-only change takes well under a minute, and a change in
the Rust code only recompiles our own crates (see [Rust crates](decisions.md#rust-crates)) and
relinks.

Release builds, signing, CI, how the Rust build is wired into Gradle and the build options are in
[decisions.md](decisions.md#building); build errors are under
[Troubleshooting](decisions.md#troubleshooting).

## Licence

Estuary is released into the public domain under The Unlicense: see [license](license).

The libraries it is built from keep their own licences. The app lists every one with its licence
text (Settings › About Estuary › Open-source licences);
[Open-source licences](decisions.md#open-source-licences) explains how that list is made.
