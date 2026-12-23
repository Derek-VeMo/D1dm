use adblock::lists::{FilterSet, ParseOptions};
use adblock::request::Request;
use adblock::Engine;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyteArray, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

const MAX_COSMETIC_SELECTORS: usize = 1200;

fn clear_pending_exception(env: &mut JNIEnv) {
    if env.exception_check().unwrap_or(false) {
        let _ = env.exception_clear();
    }
}

fn read_string(env: &mut JNIEnv, input: &JString) -> Option<String> {
    if input.is_null() {
        return None;
    }
    match env.get_string(input) {
        Ok(s) => Some(s.into()),
        Err(_) => {
            clear_pending_exception(env);
            None
        }
    }
}

fn is_http_url(url: &str) -> bool {
    url.get(..7).is_some_and(|p| p.eq_ignore_ascii_case("http://"))
        || url.get(..8).is_some_and(|p| p.eq_ignore_ascii_case("https://"))
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeCreateFromRules(
    mut env: JNIEnv,
    _class: JClass,
    rules_text: JString,
) -> jlong {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(raw) = read_string(&mut env, &rules_text) else {
            return 0;
        };
        if raw.trim().is_empty() {
            return 0;
        }
        let mut filter_set = FilterSet::new(false);
        filter_set.add_filters(raw.lines(), ParseOptions::default());
        let engine = Engine::from_filter_set(filter_set, true);
        Box::into_raw(Box::new(engine)) as jlong
    }));
    match result {
        Ok(ptr) => ptr,
        Err(_) => {
            clear_pending_exception(&mut env);
            0
        }
    }
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeDeserialize(
    mut env: JNIEnv,
    _class: JClass,
    bytes_array: JByteArray,
) -> jlong {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if bytes_array.is_null() {
            return 0;
        }
        let Ok(bytes) = env.convert_byte_array(bytes_array) else {
            clear_pending_exception(&mut env);
            return 0;
        };
        if bytes.is_empty() {
            return 0;
        }
        let mut engine = Engine::default();
        if engine.deserialize(&bytes).is_ok() {
            Box::into_raw(Box::new(engine)) as jlong
        } else {
            0
        }
    }));
    match result {
        Ok(ptr) => ptr,
        Err(_) => {
            clear_pending_exception(&mut env);
            0
        }
    }
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeSerialize(
    mut env: JNIEnv,
    _class: JClass,
    engine_ptr: jlong,
) -> jbyteArray {
    if engine_ptr == 0 {
        return std::ptr::null_mut();
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        let engine = unsafe { &*(engine_ptr as *const Engine) };
        let Ok(bytes) = engine.serialize_raw() else {
            return std::ptr::null_mut();
        };
        if bytes.is_empty() {
            return std::ptr::null_mut();
        }
        match env.byte_array_from_slice(&bytes) {
            Ok(arr) => arr.into_raw(),
            Err(_) => {
                clear_pending_exception(&mut env);
                std::ptr::null_mut()
            }
        }
    }));
    match result {
        Ok(arr) => arr,
        Err(_) => {
            clear_pending_exception(&mut env);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeCheckNetworkRequest(
    mut env: JNIEnv,
    _class: JClass,
    engine_ptr: jlong,
    url: JString,
    source_url: JString,
    request_type: JString,
) -> jboolean {
    if engine_ptr == 0 {
        return JNI_FALSE;
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        let (Some(url_str), Some(src_str), Some(type_str)) = (
            read_string(&mut env, &url),
            read_string(&mut env, &source_url),
            read_string(&mut env, &request_type),
        ) else {
            return JNI_FALSE;
        };
        if !is_http_url(&url_str) || !is_http_url(&src_str) || type_str.is_empty() {
            return JNI_FALSE;
        }
        let Ok(request) = Request::new(&url_str, &src_str, &type_str) else {
            return JNI_FALSE;
        };
        let engine = unsafe { &*(engine_ptr as *const Engine) };
        let decision = engine.check_network_request(&request);
        if decision.matched {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }));
    match result {
        Ok(flag) => flag,
        Err(_) => {
            clear_pending_exception(&mut env);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeGetCosmeticCss(
    mut env: JNIEnv,
    _class: JClass,
    engine_ptr: jlong,
    page_url: JString,
) -> jstring {
    if engine_ptr == 0 {
        return std::ptr::null_mut();
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(url_str) = read_string(&mut env, &page_url) else {
            return std::ptr::null_mut();
        };
        if !is_http_url(&url_str) {
            return std::ptr::null_mut();
        }
        let engine = unsafe { &*(engine_ptr as *const Engine) };
        let resources = engine.url_cosmetic_resources(&url_str);
        if resources.hide_selectors.is_empty() {
            return std::ptr::null_mut();
        }
        let mut css = resources
            .hide_selectors
            .into_iter()
            .take(MAX_COSMETIC_SELECTORS)
            .collect::<Vec<_>>()
            .join(",");
        if css.is_empty() {
            return std::ptr::null_mut();
        }
        css.push_str("{display:none!important;visibility:hidden!important;height:0!important;margin:0!important;padding:0!important;}");
        match env.new_string(css) {
            Ok(s) => s.into_raw(),
            Err(_) => {
                clear_pending_exception(&mut env);
                std::ptr::null_mut()
            }
        }
    }));
    match result {
        Ok(s) => s,
        Err(_) => {
            clear_pending_exception(&mut env);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeGetScriptletJs(
    mut env: JNIEnv,
    _class: JClass,
    engine_ptr: jlong,
    page_url: JString,
) -> jstring {
    if engine_ptr == 0 {
        return std::ptr::null_mut();
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(url_str) = read_string(&mut env, &page_url) else {
            return std::ptr::null_mut();
        };
        if !is_http_url(&url_str) {
            return std::ptr::null_mut();
        }
        let engine = unsafe { &*(engine_ptr as *const Engine) };
        let resources = engine.url_cosmetic_resources(&url_str);
        if resources.injected_script.is_empty() {
            return std::ptr::null_mut();
        }
        match env.new_string(resources.injected_script) {
            Ok(s) => s.into_raw(),
            Err(_) => {
                clear_pending_exception(&mut env);
                std::ptr::null_mut()
            }
        }
    }));
    match result {
        Ok(s) => s,
        Err(_) => {
            clear_pending_exception(&mut env);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeDestroy(
    _env: JNIEnv,
    _class: JClass,
    engine_ptr: jlong,
) {
    if engine_ptr != 0 {
        let _ = catch_unwind(AssertUnwindSafe(|| {
            unsafe { drop(Box::from_raw(engine_ptr as *mut Engine)) };
        }));
    }
}
