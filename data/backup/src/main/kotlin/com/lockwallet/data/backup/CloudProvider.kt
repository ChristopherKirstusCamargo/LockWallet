package com.lockwallet.data.backup

/**
 * Cloud providers that can hold an encrypted recovery package at zero operating cost and without a backend
 * (ADR 0026). Apple is intentionally absent: Sign in with Apple on Android needs the paid Apple Developer
 * Program and iCloud Drive offers no public Android storage API.
 */
enum class CloudProviderId(val code: String) { GOOGLE_DRIVE("gdrive"), MICROSOFT_ONEDRIVE("onedrive"), GITHUB_GIST("github") }

/** How the user signs in. No variant ever shows a username/password field or an embedded browser view. */
enum class SignInMethod {
    /** Android system account picker + Google Identity Services `AuthorizationClient`. */
    ANDROID_SYSTEM_AUTHORIZATION,
    /** OAuth 2.0 authorization code + PKCE (S256) in the external browser / Custom Tabs, public client, no secret. */
    EXTERNAL_BROWSER_PKCE,
    /** OAuth 2.0 Device Authorization Grant; the code is entered on the provider's own page in the external browser. */
    EXTERNAL_BROWSER_DEVICE_CODE,
}

/** Static, reviewable description of a provider. Scopes are the complete list: nothing else may be requested. */
class CloudProviderDescriptor(
    val id: CloudProviderId,
    val signIn: SignInMethod,
    val scopes: List<String>,
    /** True when the package lives in a folder hidden from the user's normal file listing and from other apps. */
    val hiddenAppFolder: Boolean,
    val recommended: Boolean,
    /** True when the UI must show and the user must accept a plain-language risk notice before sign-in starts. */
    val requiresRiskAcknowledgement: Boolean,
    /** Hosts the transport adapter may contact (HTTPS only). */
    val apiHosts: Set<String>,
)

object CloudProviders {
    val GOOGLE_DRIVE = CloudProviderDescriptor(
        id = CloudProviderId.GOOGLE_DRIVE,
        signIn = SignInMethod.ANDROID_SYSTEM_AUTHORIZATION,
        scopes = listOf("https://www.googleapis.com/auth/drive.appdata"),
        hiddenAppFolder = true,
        recommended = true,
        requiresRiskAcknowledgement = false,
        apiHosts = setOf("www.googleapis.com"),
    )

    /** `User.Read` is only for the account name and photo; no `offline_access`, so no refresh token is issued. */
    val MICROSOFT_ONEDRIVE = CloudProviderDescriptor(
        id = CloudProviderId.MICROSOFT_ONEDRIVE,
        signIn = SignInMethod.EXTERNAL_BROWSER_PKCE,
        scopes = listOf("Files.ReadWrite.AppFolder", "User.Read"),
        hiddenAppFolder = true,
        recommended = false,
        requiresRiskAcknowledgement = false,
        apiHosts = setOf("login.microsoftonline.com", "graph.microsoft.com"),
    )

    /**
     * Secret Gist with the `gist` scope (read/write on all of the user's gists; GitHub has no narrower OAuth scope).
     * A secret gist is unlisted, not private: anyone holding its URL can download the ciphertext. Gated behind a
     * risk notice and never recommended.
     */
    val GITHUB_GIST = CloudProviderDescriptor(
        id = CloudProviderId.GITHUB_GIST,
        signIn = SignInMethod.EXTERNAL_BROWSER_DEVICE_CODE,
        scopes = listOf("gist"),
        hiddenAppFolder = false,
        recommended = false,
        requiresRiskAcknowledgement = true,
        apiHosts = setOf("github.com", "api.github.com"),
    )

    val all: List<CloudProviderDescriptor> = listOf(GOOGLE_DRIVE, MICROSOFT_ONEDRIVE, GITHUB_GIST)

    fun of(id: CloudProviderId): CloudProviderDescriptor = all.first { it.id == id }
}
