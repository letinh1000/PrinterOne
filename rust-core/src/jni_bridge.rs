//! JNI bridge connecting Rust core to Kotlin `com.sureshkumar.PrintDemo.nativecore.NativePrintEngine`.

use jni::objects::{JClass, JIntArray, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jstring};
use jni::JNIEnv;

use crate::color_photo::{encode_canon_raster_bands, CanonEncodeConfig};
use crate::fast_transport::{stream_file_raw_tcp, StreamError};
use crate::heavy_file::inspect_heavy_file;
use crate::universal_drivers::encode_universal_page;

#[no_mangle]
pub extern "system" fn Java_com_sureshkumar_PrintDemo_nativecore_NativePrintEngine_nativeGetEngineInfo(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let info = "Rust NDK Core v3.3 (11 Universal Drivers + Clean UCR + 32KB TCP)";
    match env.new_string(info) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_sureshkumar_PrintDemo_nativecore_NativePrintEngine_nativeEncodeCanonStripe(
    env: JNIEnv,
    _class: JClass,
    argb_pixels: JIntArray,
    src_w: jint,
    src_h: jint,
    y_offset: jint,
    is_last_stripe: jboolean,
    printer_width_px: jint,
    render_scale: jint,
    color_mode: jboolean,
    dither_mode: jint,
    brightness: jint,
    darkness: jint,
    contrast: jint,
    photo_enhance: jboolean,
    err_state_arr: JIntArray,
) -> jbyteArray {
    let len = match env.get_array_length(&argb_pixels) {
        Ok(l) if l > 0 => l as usize,
        _ => return std::ptr::null_mut(),
    };

    let mut pixels = vec![0i32; len];
    if env.get_int_array_region(&argb_pixels, 0, &mut pixels).is_err() {
        return std::ptr::null_mut();
    }

    let state_len = env.get_array_length(&err_state_arr).unwrap_or(0).max(0) as usize;
    let mut err_state = if state_len > 0 {
        let mut v = vec![0i32; state_len];
        let _ = env.get_int_array_region(&err_state_arr, 0, &mut v);
        Some(v)
    } else {
        None
    };

    let cfg = CanonEncodeConfig {
        printer_width_px: printer_width_px.max(64) as usize,
        render_scale: render_scale.max(2) as usize,
        color_mode: color_mode != 0,
        dither_mode,
        brightness,
        darkness,
        contrast,
        photo_enhance: photo_enhance != 0,
    };

    let encoded = encode_canon_raster_bands(
        &pixels,
        src_w.max(0) as usize,
        src_h.max(0) as usize,
        y_offset.max(0) as usize,
        is_last_stripe != 0,
        cfg,
        err_state.as_deref_mut(),
    );

    if let Some(ref st) = err_state {
        let _ = env.set_int_array_region(&err_state_arr, 0, st);
    }

    match env.byte_array_from_slice(&encoded) {
        Ok(arr) => arr.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_sureshkumar_PrintDemo_nativecore_NativePrintEngine_nativeStreamFileRawTcp(
    mut env: JNIEnv,
    _class: JClass,
    file_path: JString,
    host: JString,
    port: jint,
    timeout_ms: jint,
) -> jlong {
    let path_str: String = match env.get_string(&file_path) {
        Ok(s) => s.into(),
        Err(_) => return -1,
    };
    let host_str: String = match env.get_string(&host) {
        Ok(s) => s.into(),
        Err(_) => return -2,
    };

    match stream_file_raw_tcp(&path_str, &host_str, port.clamp(1, 65535) as u16, timeout_ms.max(2000) as u64) {
        Ok(bytes) => bytes as jlong,
        Err(StreamError::ConnectFailed(_)) => -10,
        Err(StreamError::MidStreamFailed(_)) => -20,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_sureshkumar_PrintDemo_nativecore_NativePrintEngine_nativeInspectHeavyFile(
    mut env: JNIEnv,
    _class: JClass,
    file_path: JString,
) -> jstring {
    let path_str: String = match env.get_string(&file_path) {
        Ok(s) => s.into(),
        Err(_) => return std::ptr::null_mut(),
    };

    let out = match inspect_heavy_file(&path_str) {
        Ok(report) => report.to_pipe_string(),
        Err(_) => String::from("UNKNOWN|0|0"),
    };

    match env.new_string(out) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_sureshkumar_PrintDemo_nativecore_NativePrintEngine_nativeEncodeUniversalPage(
    env: JNIEnv,
    _class: JClass,
    driver_id: jint,
    argb_pixels: JIntArray,
    src_w: jint,
    src_h: jint,
    dpi: jint,
    is_first_page: jboolean,
    is_last_page: jboolean,
    dither_mode: jint,
    brightness: jint,
    darkness: jint,
    contrast: jint,
) -> jbyteArray {
    let len = match env.get_array_length(&argb_pixels) {
        Ok(l) if l > 0 => l as usize,
        _ => return std::ptr::null_mut(),
    };
    let mut pixels = vec![0i32; len];
    if env.get_int_array_region(&argb_pixels, 0, &mut pixels).is_err() {
        return std::ptr::null_mut();
    }
    let encoded = encode_universal_page(
        driver_id,
        &pixels,
        src_w.max(0) as usize,
        src_h.max(0) as usize,
        dpi.max(72) as usize,
        is_first_page != 0,
        is_last_page != 0,
        dither_mode,
        brightness,
        darkness,
        contrast,
    );
    match env.byte_array_from_slice(&encoded) {
        Ok(arr) => arr.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
