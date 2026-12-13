//! `desktop_calls`: the desktop's call media is built in (Windows or Linux, with the
//! `desktop-calls` feature, which is on by default). The code checks this one name instead of
//! the feature and the systems each time.
fn main() {
    println!("cargo::rustc-check-cfg=cfg(desktop_calls)");
    let os = std::env::var("CARGO_CFG_TARGET_OS").unwrap_or_default();
    let feature = std::env::var_os("CARGO_FEATURE_DESKTOP_CALLS").is_some();
    if feature && (os == "windows" || os == "linux") {
        println!("cargo::rustc-cfg=desktop_calls");
    }
}
