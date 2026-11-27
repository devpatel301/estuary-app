# Estuary

An Android messaging app that shows Matrix and WhatsApp chats in one unified inbox. Matrix
connects to any homeserver you choose; WhatsApp connects directly from the device as a linked
device. There are no bridges and no hosted service.

- **UI:** Kotlin + Jetpack Compose (Material 3), in `app/`.
- **Core:** one Rust crate that owns all networking, storage and business logic, in `core/`.
- **Bridge:** [UniFFI](https://mozilla.github.io/uniffi-rs/) generates the Kotlin bindings from the
  Rust core at build time. The core exposes its own small unified API (no `matrix-sdk-ffi`).

> Status: **Milestone 1.** The build pipeline works end to end, and a diagnostics screen calls the
> Rust core: one sync call, one async call, and one Rust-to-Kotlin event stream. Matrix and
> WhatsApp come in milestones 2 and 3.

## Repository layout

```
Cargo.toml              Cargo workspace (all Rust dependency versions pinned here)
Cargo.lock              committed; release builds use --locked
rust-toolchain.toml     pinned Rust toolchain + Android targets (rustup installs them)
core/                   estuary-core: the Rust core (cdylib libestuary_core.so)
  uniffi.toml           Kotlin binding settings (package com.example.estuary.core)
  src/api.rs            the UniFFI-exported surface, and the only API Kotlin sees
  src/runtime.rs        the single shared Tokio runtime
  src/error.rs          CoreError, which becomes CoreException in Kotlin
uniffi-bindgen/         host tool that generates Kotlin from the built .so (same UniFFI version)
buildSrc/               Gradle task classes that run cargo-ndk and uniffi-bindgen
app/                    the Android app
  src/main/java/com/example/estuary/
    EstuaryApplication.kt   owns the EstuaryCore instance (moves to SyncService in milestone 5)
    core/CoreFlows.kt       Flow adapters over the core's listener + TaskHandle callbacks
    ui/diagnostics/         milestone 1 smoke-test screen
```

## Prerequisites

| Tool | Version | Notes |
|---|---|---|
| Android Studio / Android SDK | SDK Platform 37 | `local.properties` → `sdk.dir` (Studio writes it) |
| Android NDK | **27.1.12297006** | SDK Manager → SDK Tools → NDK (Side by side). Version is set in `gradle/libs.versions.toml` (`ndk`) |
| JDK | 25 | Gradle daemon toolchain (`gradle/gradle-daemon-jvm.properties`) |
| rustup | any recent | <https://rustup.rs>. The toolchain itself is pinned by `rust-toolchain.toml` |
| Rust | **1.100.0** | Installed automatically on first `cargo` run, with the Android targets |
| cargo-ndk | **4.1.2** | `cargo install cargo-ndk --version 4.1.2 --locked` |

Windows builds also need the MSVC C++ build tools, because rustup's Windows toolchain uses them to
link host tools such as `uniffi-bindgen`. On Windows on ARM, the NDK's x86-64 clang runs under
emulation; that works fine.

## Building

From the repository root:

```sh
./gradlew assembleDebug        # debug APK → app/build/outputs/apk/debug/
./gradlew installDebug         # build and install on the connected device
```

In Android Studio, just press **Run**. The Rust core is compiled as part of the normal build.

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
   and registers `<dir>` as a generated `jniLibs` source. Output goes to
   `app/build/generated/jniLibs/…`.
2. **`uniffiBindgen<Variant>`** runs the workspace's own `uniffi-bindgen` in library mode against
   the `.so` from step 1. It registers the generated `estuary_core.kt` as a Kotlin source. Because
   the bindings are read from the very library that ships in the APK, they cannot drift from it.

Gradle skips both tasks when no Rust input changed. When something did change, cargo's own
incremental build keeps the work small.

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
device's ABI, and only that one is compiled. This makes debug builds roughly 3× faster.

Put persistent settings in `~/.gradle/gradle.properties`, not in the repo.

### 16 KB page size

Google Play requires 16 KB-aligned native libraries for apps targeting Android 15+. With NDK r27,
cargo-ndk adds `-Wl,-z,max-page-size=16384` for 64-bit targets. To verify:

```sh
$NDK/toolchains/llvm/prebuilt/<host>/bin/llvm-readelf -lW libestuary_core.so | grep LOAD   # Align 0x4000
```

## Working on the Rust core

```sh
cargo test -p estuary-core                       # unit tests on the host
cargo clippy --workspace --all-targets -- -D warnings
cargo fmt --all
```

To generate the Kotlin bindings by hand, for example to read them:

```sh
cargo ndk -t arm64-v8a -P 31 -o /tmp/jni build -p estuary-core
cargo run -p uniffi-bindgen -- generate --language kotlin --no-format \
    --metadata-no-deps --out-dir /tmp/kotlin /tmp/jni/arm64-v8a/libestuary_core.so
```

### API conventions

These are already used in `core/src/api.rs`; keep new APIs consistent with them.

- **One object, one runtime.** Kotlin creates a single `EstuaryCore`. All async work runs on the
  one Tokio runtime in `runtime.rs`. Exported `async fn`s wrap their body in `runtime::run(...)`.
  UniFFI polls them from Kotlin coroutine threads, which have no Tokio context. If the Kotlin
  coroutine is cancelled, the Rust task is aborted. (UniFFI's `async_runtime = "tokio"` is
  deliberately not used, because it would run futures on a second, private runtime.)
- **Streams are push-based.** Kotlin passes a listener (a `#[uniffi::export(foreign)]` trait) and
  gets back a `TaskHandle`. `core/CoreFlows.kt` wraps that pair in a `callbackFlow`, so
  collecting starts the Rust task and cancelling stops it.
- **Errors** are variants of `CoreError` (thiserror), carrying context strings. Kotlin sees a
  sealed `CoreException`, and its `toString()` is the Rust `Display` text.
- **Bounded resources.** The runtime is capped at 4 worker threads. Caches added later must be
  bounded too, because Android 17 enforces per-app memory limits.

## Pinned dependencies

Rust (exact versions in `Cargo.toml`):

| Crate | Version | License |
|---|---|---|
| uniffi | 0.33.0 | MPL-2.0 |
| tokio | 1.54.1 | MIT |
| thiserror | 2.0.21 | MIT OR Apache-2.0 |
| cargo-ndk (tool) | 4.1.2 | Apache-2.0 OR MIT |

Planned for later milestones (checked, not yet added): `matrix-sdk` / `matrix-sdk-ui` 0.20.0
(Apache-2.0, MSRV 1.96) and `whatsapp-rust` 0.7.0 (MIT, MSRV 1.94).

Android (exact versions in `gradle/libs.versions.toml`): JNA 5.19.1 (AAR, Apache-2.0 / LGPL-2.1
dual-licensed; Estuary uses it under Apache-2.0), kotlinx-coroutines 1.11.0, AndroidX Lifecycle
2.11.1, Activity Compose 1.13.0, Core KTX 1.19.1, Compose BOM 2026.02.01. The newer BOM
2026.11.x (Compose 1.13) needs compileSdk 37.1, so install SDK Platform 37.1 before bumping it.

## Troubleshooting

- **`cargo not found at …` / `program not found`**: install rustup, or set `estuary.cargo` in
  `~/.gradle/gradle.properties`.
- **`Could not find an NDK` / cargo-ndk cannot find the NDK**: install NDK 27.1.12297006 with the
  SDK Manager, or change `ndk` in `gradle/libs.versions.toml` to a version you have installed.
- **`UniFFI API checksum mismatch` or `UnsatisfiedLinkError` at runtime**: the bindings and the
  `.so` came from different builds. Run `./gradlew clean` and rebuild.
- **Release build fails with "lock file needs to be updated"**: you changed `Cargo.toml`. Run
  `cargo update -w` (or any `cargo build`) and commit the new `Cargo.lock`.
- **Random "path not found" errors, or an APK with only one ABI, after building from the terminal**:
  Android Studio and `./gradlew` both write `app/build/`. Don't run them at the same time. Also,
  a Studio *Run* deliberately builds only the device's ABI.
