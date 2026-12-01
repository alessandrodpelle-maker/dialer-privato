//! dialer_core: tutta la logica non-UI del dialer, compilata per arm64-v8a
//! e caricata da Kotlin con `System.loadLibrary("dialer_core")`.

pub mod crypto;
pub mod phone;
pub mod recorder;
pub mod t9;

#[cfg(target_os = "android")]
mod jni_bridge;
