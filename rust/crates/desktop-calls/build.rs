//! Compiles the H.264 shims (src/h264_encoder.cpp, src/h264_decoder.c) against the headers of
//! LiveKit's prebuilt WebRTC, whose OpenH264 and FFmpeg they call: the same build webrtc-sys links.

use std::{env, path::PathBuf};

fn main() {
    println!("cargo:rerun-if-changed=src/h264_encoder.cpp");
    println!("cargo:rerun-if-changed=src/h264_decoder.c");
    let os = env::var("CARGO_CFG_TARGET_OS").unwrap_or_default();
    let arch = match env::var("CARGO_CFG_TARGET_ARCH").unwrap_or_default().as_str() {
        "aarch64" => "arm64",
        "x86_64" => "x64",
        other => panic!("no H.264 shims for {other}"),
    };
    let ffmpeg_os = match os.as_str() {
        "windows" => "win",
        "linux" => "linux",
        other => panic!("no H.264 shims for {other}"),
    };
    // Downloads it unless webrtc-sys already has (the same folder, locked while it downloads).
    webrtc_sys_build::download_webrtc().expect("LiveKit's prebuilt WebRTC");
    let third_party: PathBuf = webrtc_sys_build::webrtc_dir().join("include").join("third_party");

    cc::Build::new()
        .cpp(true)
        .std("c++17")
        .file("src/h264_encoder.cpp")
        .include(third_party.join("openh264/src/codec/api/wels"))
        .warnings(false)
        .compile("estuary_h264_encoder");

    let mut decoder = cc::Build::new();
    decoder
        .file("src/h264_decoder.c")
        .include(third_party.join(format!("ffmpeg/chromium/config/Chrome/{ffmpeg_os}/{arch}")))
        .include(third_party.join("ffmpeg"))
        .warnings(false);
    // LiveKit's Linux builds rename the bundled FFmpeg's symbols with an LK_ prefix (llvm-objcopy
    // in webrtc-sys/libwebrtc/build_linux.sh), so they don't clash with a system FFmpeg.
    if os == "linux" {
        decoder.define("EST_FFMPEG_LK_PREFIX", None);
    }
    decoder.compile("estuary_h264_decoder");

    // webrtc-sys builds WebRTC's Linux screen capture (the desktop portal, over GLib's D-Bus)
    // against GLib's headers but doesn't link GLib, leaving its symbols to whatever loaded it
    // first; Rust binds every symbol when the library loads, so the core wouldn't load at all
    // where nothing had. Every Linux desktop has these (libglib2.0-dev to build).
    if os == "linux" {
        for lib in ["gio-2.0", "gobject-2.0", "glib-2.0"] {
            println!("cargo:rustc-link-lib=dylib={lib}");
            // This crate's own test programs list them before WebRTC's archive, where
            // --as-needed drops them; link arguments come last (the core's link has them in order).
            println!("cargo:rustc-link-arg=-l{lib}");
        }
    }
}
