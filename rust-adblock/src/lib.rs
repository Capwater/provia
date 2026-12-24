use std::sync::RwLock;

use adblock::engine::Engine;
use adblock::lists::{FilterSet, ParseOptions};
use adblock::request::Request;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyteArray, jint, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use once_cell::sync::Lazy;

static ENGINE: Lazy<RwLock<Engine>> = Lazy::new(|| RwLock::new(Engine::default()));

fn read_string(env: &mut JNIEnv, s: &JString) -> Option<String> {
    env.get_string(s).ok().map(|js| js.into())
}

fn empty_jstring(env: &mut JNIEnv) -> jstring {
    env.new_string("").map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

/// Compile filter lists (separated by newlines) into the active engine.
/// Returns the number of accepted rules (approximate non-empty lines parsed).
#[no_mangle]
pub extern "system" fn Java_com_provia_browser_adblock_AdblockNative_nativeLoadRules(
    mut env: JNIEnv,
    _class: JClass,
    rules_text: JString,
) -> jint {
    let Some(text) = read_string(&mut env, &rules_text) else {
        return 0;
    };

    let lines: Vec<String> = text
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty() && !l.starts_with('!'))
        .map(ToOwned::to_owned)
        .collect();
    let count = lines.len() as jint;

    let mut filter_set = FilterSet::new(true);
    filter_set.add_filters(&lines, ParseOptions::default());
    let engine = Engine::from_filter_set(filter_set, true);

    if let Ok(mut guard) = ENGINE.write() {
        *guard = engine;
        count
    } else {
        0
    }
}

/// Serialize the compiled engine to binary bytes for fast cold-start caching.
#[no_mangle]
pub extern "system" fn Java_com_provia_browser_adblock_AdblockNative_nativeSerialize(
    env: JNIEnv,
    _class: JClass,
) -> jbyteArray {
    let Ok(guard) = ENGINE.read() else {
        return std::ptr::null_mut();
    };
    let bytes = guard.serialize();
    match env.byte_array_from_slice(&bytes) {
        Ok(arr) => arr.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

/// Restore the compiled engine from previously serialized binary bytes.
#[no_mangle]
pub extern "system" fn Java_com_provia_browser_adblock_AdblockNative_nativeDeserialize(
    env: JNIEnv,
    _class: JClass,
    data: JByteArray,
) -> jboolean {
    let Ok(bytes) = env.convert_byte_array(data) else {
        return JNI_FALSE;
    };
    let mut engine = Engine::default();
    if engine.deserialize(&bytes).is_ok() {
        if let Ok(mut guard) = ENGINE.write() {
            *guard = engine;
            return JNI_TRUE;
        }
    }
    JNI_FALSE
}

/// Check if a network request should be blocked.
#[no_mangle]
pub extern "system" fn Java_com_provia_browser_adblock_AdblockNative_nativeShouldBlock(
    mut env: JNIEnv,
    _class: JClass,
    url: JString,
    source_url: JString,
    request_type: JString,
) -> jboolean {
    let Some(u) = read_string(&mut env, &url) else {
        return JNI_FALSE;
    };
    let src = read_string(&mut env, &source_url).unwrap_or_default();
    let rtype = read_string(&mut env, &request_type).unwrap_or_else(|| "other".to_string());

    let Ok(req) = Request::new(&u, &src, &rtype) else {
        return JNI_FALSE;
    };
    let Ok(guard) = ENGINE.read() else {
        return JNI_FALSE;
    };

    let result = guard.check_network_request(&req);
    if result.matched && result.exception.is_none() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

/// Return cosmetic hide CSS selectors joined as a single CSS rule string for a page URL.
#[no_mangle]
pub extern "system" fn Java_com_provia_browser_adblock_AdblockNative_nativeGetCosmeticCss(
    mut env: JNIEnv,
    _class: JClass,
    page_url: JString,
) -> jstring {
    let Some(url) = read_string(&mut env, &page_url) else {
        return empty_jstring(&mut env);
    };
    let Ok(guard) = ENGINE.read() else {
        return empty_jstring(&mut env);
    };

    let resources = guard.url_cosmetic_resources(&url);
    if resources.hide_selectors.is_empty() {
        return empty_jstring(&mut env);
    }

    let css = format!(
        "{} {{ display: none !important; }}",
        resources.hide_selectors.into_iter().collect::<Vec<_>>().join(", ")
    );
    env.new_string(css)
        .map(|s| s.into_raw())
        .unwrap_or_else(|_| empty_jstring(&mut env))
}
