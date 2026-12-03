//! Derive macros for the types estuary-core exports to Kotlin that are defined in estuary-base
//! (so the network crates can use them too).
//!
//! UniFFI generates one Kotlin package per crate, so the bindings stay in one package
//! (`chat.estuary.core`) only if estuary-core declares every exported item. For a type defined in
//! another crate, UniFFI's way is a *remote* declaration in the exporting crate: a copy of the
//! type under `#[uniffi::remote(Record)]` (or `Enum`, `Error`). These derives write that copy, so
//! each type is still written once:
//!
//! - `#[derive(estuary_ffi::Record)]` on a struct in estuary-base defines a macro,
//!   `estuary_base::__uniffi_remote_<Type>!()`, that expands to the remote declaration;
//! - estuary-core invokes it once (`core/src/api/remote.rs`), which gives the type the same
//!   Kotlin class (name, fields, defaults and doc comments) as `#[derive(uniffi::Record)]` did.
//!
//! `Enum` does the same for enums (`uniffi::Enum`) and `Error` for error enums (`uniffi::Error`).
//! `#[uniffi(...)]` attributes (e.g. `#[uniffi(default = None)]` on a field) are accepted on the
//! type and passed on; other attributes (`serde`, `error`, …) stay with the real definition only.

use proc_macro::TokenStream;
use quote::{format_ident, quote};
use syn::{Attribute, Data, DeriveInput, parse_macro_input};

/// A struct exported as a UniFFI record by estuary-core. See the crate docs.
#[proc_macro_derive(Record, attributes(uniffi))]
pub fn derive_record(input: TokenStream) -> TokenStream {
    remote_declaration_macro(parse_macro_input!(input as DeriveInput), "Record")
}

/// An enum exported as a UniFFI enum by estuary-core. See the crate docs.
#[proc_macro_derive(Enum, attributes(uniffi))]
pub fn derive_enum(input: TokenStream) -> TokenStream {
    remote_declaration_macro(parse_macro_input!(input as DeriveInput), "Enum")
}

/// An enum exported as a UniFFI error by estuary-core. See the crate docs.
#[proc_macro_derive(Error, attributes(uniffi))]
pub fn derive_error(input: TokenStream) -> TokenStream {
    remote_declaration_macro(parse_macro_input!(input as DeriveInput), "Error")
}

/// `macro_rules! __uniffi_remote_<Type> { () => { #[::uniffi::remote(<kind>)] <type> } }`, with
/// only the doc and `uniffi` attributes of the type, its fields and variants.
fn remote_declaration_macro(mut item: DeriveInput, kind: &str) -> TokenStream {
    keep_ffi_attributes(&mut item.attrs);
    match &mut item.data {
        Data::Struct(data) => {
            for field in &mut data.fields {
                keep_ffi_attributes(&mut field.attrs);
            }
        }
        Data::Enum(data) => {
            for variant in &mut data.variants {
                keep_ffi_attributes(&mut variant.attrs);
                for field in &mut variant.fields {
                    keep_ffi_attributes(&mut field.attrs);
                }
            }
        }
        Data::Union(_) => {
            return syn::Error::new_spanned(&item.ident, "unions cannot cross the FFI")
                .to_compile_error()
                .into();
        }
    }
    let kind = format_ident!("{kind}");
    let macro_name = format_ident!("__uniffi_remote_{}", item.ident);
    quote! {
        #[doc(hidden)]
        #[macro_export]
        macro_rules! #macro_name {
            () => {
                #[::uniffi::remote(#kind)]
                #item
            };
        }
    }
    .into()
}

fn keep_ffi_attributes(attributes: &mut Vec<Attribute>) {
    attributes.retain(|a| a.path().is_ident("doc") || a.path().is_ident("uniffi"));
}
