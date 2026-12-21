//! C functions for LinDeck's on-device pairing (PairingHost.swift).
//!
//! iOS 27 pairs with a computer that advertises `_remotepairing-pairable-host._tcp`: the user picks
//! it in Settings and types the PIN it shows. LinDeck is that computer here: `lp_host_new` binds a
//! TCP listener and returns the port and TXT records, which Swift advertises with NetService (raw
//! multicast sockets need an entitlement sideloaded apps don't get); `lp_host_accept` waits for the
//! device, pairs, and returns the pairing file (XML plist) that StikJIT reads.

use std::ffi::{CStr, CString, c_char, c_void};
use std::net::{Ipv4Addr, TcpListener};
use std::ptr::null_mut;
use std::sync::Arc;

use idevice::remote_pairing::{PairableHost, PairableHostInfo, RpPairingFile, RpPairingSocket};
use tokio::sync::Notify;

pub struct LpHost {
    listener: Option<TcpListener>,
    pairing_file: RpPairingFile,
    host_info: PairableHostInfo,
    cancel: Arc<Notify>,
}

fn cstring(s: &str) -> *mut c_char {
    CString::new(s.replace('\0', "")).map(CString::into_raw).unwrap_or(null_mut())
}

/// Binds the listener and makes this host's keys. Returns NULL on failure. `out_port` receives the
/// port; `out_txt_json` a JSON object of the TXT records; `out_identifier` the service's instance
/// name. Free the strings with `lp_string_free`.
///
/// # Safety
/// `name` and `model` must be valid C strings; the out pointers must be valid.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn lp_host_new(
    name: *const c_char,
    model: *const c_char,
    out_port: *mut u16,
    out_txt_json: *mut *mut c_char,
    out_identifier: *mut *mut c_char,
) -> *mut LpHost {
    let (Some(name), Some(model)) = (
        unsafe { name.as_ref() }.and_then(|_| unsafe { CStr::from_ptr(name) }.to_str().ok()),
        unsafe { model.as_ref() }.and_then(|_| unsafe { CStr::from_ptr(model) }.to_str().ok()),
    ) else {
        return null_mut();
    };
    let Ok(listener) = TcpListener::bind((Ipv4Addr::UNSPECIFIED, 0)) else {
        return null_mut();
    };
    let Ok(port) = listener.local_addr().map(|a| a.port()) else {
        return null_mut();
    };
    let pairing_file = RpPairingFile::generate(name);
    let host_info = PairableHostInfo::generate(name, model);
    let identifier = pairing_file.identifier().to_string();
    let txt: serde_json::Map<String, serde_json::Value> = host_info
        .mdns_txt_records(&identifier)
        .into_iter()
        .map(|(k, v)| (k, serde_json::Value::String(v)))
        .collect();
    unsafe {
        *out_port = port;
        *out_txt_json = cstring(&serde_json::Value::Object(txt).to_string());
        *out_identifier = cstring(&identifier);
    }
    Box::into_raw(Box::new(LpHost {
        listener: Some(listener),
        pairing_file,
        host_info,
        cancel: Arc::new(Notify::new()),
    }))
}

/// Waits for the device to connect and pairs. `pin_callback` receives the 6-digit PIN to show.
/// Returns 0 and the pairing file in `out_data`/`out_len` (free with `lp_bytes_free`), or 1 and a
/// message in `out_error` (free with `lp_string_free`). Blocks; `lp_host_cancel` ends it.
///
/// # Safety
/// `host` must come from `lp_host_new`; the out pointers must be valid.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn lp_host_accept(
    host: *mut LpHost,
    pin_callback: Option<extern "C" fn(pin: *const c_char, context: *mut c_void)>,
    pin_context: *mut c_void,
    out_data: *mut *mut u8,
    out_len: *mut usize,
    out_error: *mut *mut c_char,
) -> i32 {
    let Some(host) = (unsafe { host.as_mut() }) else {
        return 1;
    };
    let Some(listener) = host.listener.take() else {
        unsafe { *out_error = cstring("already used") };
        return 1;
    };
    struct Ctx(*mut c_void);
    unsafe impl Send for Ctx {}
    let ctx = Ctx(pin_context);
    let cancel = host.cancel.clone();
    let host_info = host.host_info.clone();
    let pairing_file = &mut host.pairing_file;
    let runtime = match tokio::runtime::Builder::new_current_thread().enable_all().build() {
        Ok(r) => r,
        Err(e) => {
            unsafe { *out_error = cstring(&e.to_string()) };
            return 1;
        }
    };
    let result: Result<(), String> = runtime.block_on(async move {
        listener.set_nonblocking(true).map_err(|e| e.to_string())?;
        let listener = tokio::net::TcpListener::from_std(listener).map_err(|e| e.to_string())?;
        let pair = async {
            let (stream, _) = listener.accept().await.map_err(|e| e.to_string())?;
            let socket = RpPairingSocket::new_device(stream);
            let mut responder = PairableHost::new(socket, host_info);
            responder
                .accept(pairing_file, |pin| async move {
                    if let (Some(cb), Ok(cpin)) = (pin_callback, CString::new(pin)) {
                        cb(cpin.as_ptr(), ctx.0);
                    }
                })
                .await
                .map(|_| ())
                .map_err(|e| e.to_string())
        };
        tokio::select! {
            _ = cancel.notified() => Err("canceled".to_string()),
            r = pair => r,
        }
    });
    match result {
        Ok(()) => {
            let bytes = host.pairing_file.to_bytes().into_boxed_slice();
            unsafe {
                *out_len = bytes.len();
                *out_data = Box::into_raw(bytes) as *mut u8;
            }
            0
        }
        Err(e) => {
            unsafe { *out_error = cstring(&e) };
            1
        }
    }
}

/// Ends a waiting `lp_host_accept` (it returns "canceled"). Safe from any thread.
///
/// # Safety
/// `host` must come from `lp_host_new` and not be freed.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn lp_host_cancel(host: *const LpHost) {
    if let Some(host) = unsafe { host.as_ref() } {
        host.cancel.notify_one();
    }
}

/// # Safety
/// `host` must come from `lp_host_new`, once, after `lp_host_accept` returned.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn lp_host_free(host: *mut LpHost) {
    if !host.is_null() {
        drop(unsafe { Box::from_raw(host) });
    }
}

/// # Safety
/// `s` must come from this library.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn lp_string_free(s: *mut c_char) {
    if !s.is_null() {
        drop(unsafe { CString::from_raw(s) });
    }
}

/// # Safety
/// `data`/`len` must come from `lp_host_accept`.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn lp_bytes_free(data: *mut u8, len: usize) {
    if !data.is_null() {
        drop(unsafe { Box::from_raw(std::ptr::slice_from_raw_parts_mut(data, len)) });
    }
}
