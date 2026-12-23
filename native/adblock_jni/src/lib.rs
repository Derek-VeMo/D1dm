use adblock::Engine;
use adblock::lists::{FilterSet, ParseOptions};
use adblock::request::Request;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

fn read_string(env: &mut JNIEnv, input: &JString) -> Option<String> {
    env.get_string(input).ok().map(|s| s.into())
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeCreateFromRules(
    mut env: JNIEnv,
    _class: JClass,
    rules_text: JString,
) -> jlong {
    let Some(raw) = read_string(&mut env, &rules_text) else {
        return 0;
    };
    let mut filter_set = FilterSet::new(false);
    filter_set.add_filters(raw.lines(), ParseOptions::default());
    let engine = Engine::from_filter_set(filter_set, true);
    Box::into_raw(Box::new(engine)) as jlong
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeDeserialize(
    env: JNIEnv,
    _class: JClass,
    bytes_array: JByteArray,
) -> jlong {
    let Ok(bytes) = env.convert_byte_array(bytes_array) else {
        return 0;
    };
    let mut engine = Engine::default();
    if engine.deserialize(&bytes).is_ok() {
        Box::into_raw(Box::new(engine)) as jlong
    } else {
        0
    }
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeSerialize(
    env: JNIEnv,
    _class: JClass,
    engine_ptr: jlong,
) -> jni::sys::jbyteArray {
    if engine_ptr == 0 {
        return std::ptr::null_mut();
    }
    let engine = unsafe { &*(engine_ptr as *const Engine) };
    let Ok(bytes) = engine.serialize_raw() else {
        return std::ptr::null_mut();
    };
    match env.byte_array_from_slice(&bytes) {
        Ok(arr) => arr.into_raw(),
        Err(_) => std::ptr::null_mut(),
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
    let (Some(url_str), Some(src_str), Some(type_str)) = (
        read_string(&mut env, &url),
        read_string(&mut env, &source_url),
        read_string(&mut env, &request_type),
    ) else {
        return JNI_FALSE;
    };
    let Ok(request) = Request::new(&url_str, &src_str, &type_str) else {
        return JNI_FALSE;
    };
    let engine = unsafe { &*(engine_ptr as *const Engine) };
    let result = engine.check_network_request(&request);
    if result.matched { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeGetCosmeticCss(
    mut env: JNIEnv,
    _class: JClass,
    engine_ptr: jlong,
    page_url: JString,
) -> jni::sys::jstring {
    if engine_ptr == 0 {
        return std::ptr::null_mut();
    }
    let Some(url_str) = read_string(&mut env, &page_url) else {
        return std::ptr::null_mut();
    };
    let engine = unsafe { &*(engine_ptr as *const Engine) };
    let resources = engine.url_cosmetic_resources(&url_str);
    if resources.hide_selectors.is_empty() {
        return std::ptr::null_mut();
    }
    let mut css = resources.hide_selectors.into_iter().collect::<Vec<_>>().join(",");
    css.push_str("{display:none!important;visibility:hidden!important;height:0!important;margin:0!important;padding:0!important;}");
    match env.new_string(css) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeGetScriptletJs(
    mut env: JNIEnv,
    _class: JClass,
    engine_ptr: jlong,
    page_url: JString,
) -> jni::sys::jstring {
    if engine_ptr == 0 {
        return std::ptr::null_mut();
    }
    let Some(url_str) = read_string(&mut env, &page_url) else {
        return std::ptr::null_mut();
    };
    let engine = unsafe { &*(engine_ptr as *const Engine) };
    let resources = engine.url_cosmetic_resources(&url_str);
    if resources.injected_script.is_empty() {
        return std::ptr::null_mut();
    }
    match env.new_string(resources.injected_script) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "C" fn Java_com_example_engine_browser_NativeAdBlockEngine_nativeDestroy(
    _env: JNIEnv,
    _class: JClass,
    engine_ptr: jlong,
) {
    if engine_ptr != 0 {
        unsafe { drop(Box::from_raw(engine_ptr as *mut Engine)) };
    }
}
