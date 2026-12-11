package com.lockwallet.app

import android.app.Activity
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Native Google Drive authorization through Google Play services (AuthorizationClient). Requests only
 * `drive.appdata` (a hidden folder only this app can see), never offline access, an ID token or a server auth code.
 * Google matches the app by package name + signing certificate (the Android OAuth client), so no client id or secret
 * is sent from here. The access token is handed over in memory and never written to disk by the app.
 */
internal object GoogleDriveAuth {
    const val SCOPE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"

    fun request(): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(SCOPE_APPDATA)))
        .build()

    /**
     * Runs the authorization. [resolve] shows Google's account picker / consent sheet when Play services asks for it
     * and returns its activity result (null if it could not be shown).
     */
    suspend fun authorize(activity: Activity, resolve: suspend (IntentSenderRequest) -> ActivityResult?): GoogleAuthResult {
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(activity) != ConnectionResult.SUCCESS) {
            return GoogleAuthResult.Unavailable
        }
        val client = Identity.getAuthorizationClient(activity)
        val first = try { client.authorize(request()).await() } catch (e: ApiException) { return map(e) } catch (_: Exception) {
            return GoogleAuthResult.Failed
        }
        val result = if (first.hasResolution()) {
            val pending = first.pendingIntent ?: return GoogleAuthResult.Failed
            val r = resolve(IntentSenderRequest.Builder(pending.intentSender).build()) ?: return GoogleAuthResult.Failed
            if (r.resultCode != Activity.RESULT_OK) return GoogleAuthResult.Cancelled
            try { client.getAuthorizationResultFromIntent(r.data) } catch (e: ApiException) { return map(e) }
        } else first
        return token(result)
    }

    internal fun token(result: AuthorizationResult): GoogleAuthResult {
        if (result.grantedScopes.none { it == SCOPE_APPDATA }) return GoogleAuthResult.Cancelled
        val t = result.accessToken ?: return GoogleAuthResult.Failed
        if (t.isEmpty()) return GoogleAuthResult.Failed
        return GoogleAuthResult.Token(t.toCharArray())
    }

    private fun map(e: ApiException): GoogleAuthResult = when (e.statusCode) {
        CommonStatusCodes.CANCELED -> GoogleAuthResult.Cancelled
        CommonStatusCodes.API_NOT_CONNECTED, CommonStatusCodes.SERVICE_DISABLED, CommonStatusCodes.SERVICE_VERSION_UPDATE_REQUIRED ->
            GoogleAuthResult.Unavailable
        else -> GoogleAuthResult.Failed
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { cont.resume(it) }
        addOnFailureListener { cont.resumeWith(Result.failure(it)) }
        addOnCanceledListener { cont.resumeWith(Result.failure(IllegalStateException("cancelled"))) }
    }
}
