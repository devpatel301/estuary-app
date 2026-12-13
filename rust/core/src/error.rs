//! Errors that cross the FFI boundary.
//!
//! [`CoreError`] is defined in estuary-base, so every crate returns the same type; this module
//! exports it to Kotlin (as the sealed exception class `CoreException`) together with its
//! `Display` text.

pub use estuary_base::error::CoreError;

// `CoreError`'s UniFFI conversions (see `estuary_ffi`).
estuary_base::__uniffi_remote_CoreError!();

/// Exports `CoreError`'s `Display`, so the Kotlin exception's `toString()` uses the `#[error]`
/// text.
///
/// `#[uniffi::export(Display)]` adds an inherent method to the type it is on, which Rust only
/// allows in the crate that defines the type. So it is put on this stand-in instead: it has the
/// same name and crosses the FFI exactly like `CoreError` (its conversions delegate to
/// `CoreError`'s), so for UniFFI it is the same type.
mod display {
    use std::fmt;

    use uniffi::{FfiConverter, MetadataBuffer};

    type Remote = estuary_base::error::CoreError;

    #[uniffi::export(Display)]
    pub(super) struct CoreError(pub(super) Remote);

    impl fmt::Display for CoreError {
        fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            fmt::Display::fmt(&self.0, f)
        }
    }

    // SAFETY: the same FFI representation as `CoreError`: every conversion is `CoreError`'s.
    unsafe impl FfiConverter<crate::UniFfiTag> for CoreError {
        uniffi::ffi_converter_rust_buffer_lift_and_lower!(crate::UniFfiTag);

        fn write(obj: Self, buf: &mut Vec<u8>) {
            <Remote as FfiConverter<crate::UniFfiTag>>::write(obj.0, buf);
        }

        fn try_read(buf: &mut &[u8]) -> uniffi::Result<Self> {
            <Remote as FfiConverter<crate::UniFfiTag>>::try_read(buf).map(Self)
        }

        const TYPE_ID_META: MetadataBuffer =
            <Remote as FfiConverter<crate::UniFfiTag>>::TYPE_ID_META;
    }

    uniffi::derive_ffi_traits!(local CoreError);

    #[cfg(test)]
    mod tests {
        use super::{CoreError, Remote};

        #[test]
        fn exported_display_is_the_error_text() {
            let error = Remote::not_found("chat !a:b");
            let expected = error.to_string();
            assert_eq!(CoreError(error).uniffi_trait_display(), expected);
        }
    }
}
