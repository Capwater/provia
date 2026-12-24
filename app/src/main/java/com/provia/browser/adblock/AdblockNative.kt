package com.provia.browser.adblock

/**
 * JNI bridge into `libadblock_jni.so` (built from `rust-adblock/`).
 */
object AdblockNative {
    @Volatile
    var isLoaded: Boolean = false
        private set

    init {
        isLoaded = try {
            System.loadLibrary("adblock_jni")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    external fun nativeLoadRules(rulesText: String): Int
    external fun nativeSerialize(): ByteArray?
    external fun nativeDeserialize(data: ByteArray): Boolean
    external fun nativeShouldBlock(
        url: String,
        sourceUrl: String,
        requestType: String,
        method: String
    ): Boolean
    external fun nativeGetCosmeticCss(pageUrl: String): String
    external fun nativeGetCosmeticScript(pageUrl: String): String
}
