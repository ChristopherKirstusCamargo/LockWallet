# Keep JNI entry points in PrivacyRingNative intact under R8 minification.
-keep class com.lockwallet.custody.local.privacy.PrivacyRingNative {
    native <methods>;
}
