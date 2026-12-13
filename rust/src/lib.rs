//! dialer_core: tutta la logica non-UI del dialer, compilata per arm64-v8a
//! e caricata da Kotlin con `System.loadLibrary("dialer_core")`.

pub mod aziende;
pub mod codec;
pub mod crypto;
#[cfg(target_os = "android")]
mod mediacodec;
pub mod phone;
pub mod premium;
pub mod quiet;
pub mod recorder;
pub mod spam;
pub mod t9;

#[cfg(target_os = "android")]
mod jni_bridge;
