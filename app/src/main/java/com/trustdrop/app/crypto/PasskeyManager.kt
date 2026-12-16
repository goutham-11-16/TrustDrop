package com.trustdrop.app.crypto

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.gms.tasks.Task
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class GoogleFirebaseSignInResult(
    val idToken: String,
    val email: String?,
    val displayName: String?,
)

/**
 * Wraps AndroidX [CredentialManager] for 1-tap Passkey creation & restore across reinstalls,
 * and Phone-only Sign in with Google via Firebase Authentication.
 */
object PasskeyManager {

    private const val FALLBACK_WEB_CLIENT_ID =
        "836533628567-eisge12pbv1rvpr1nkk2okbg4a702g6r.apps.googleusercontent.com"

    private fun findActivity(context: Context): Activity? {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur
            cur = cur.baseContext
        }
        return null
    }

    private fun resolveWebClientId(context: Context): String {
        val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
        if (resId != 0) {
            val resolved = runCatching { context.getString(resId) }.getOrNull()?.trim()
            if (!resolved.isNullOrBlank()) return resolved
        }
        return FALLBACK_WEB_CLIENT_ID
    }

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { err ->
            if (cont.isActive) cont.resumeWithException(err)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.cancel()
        }
    }

    suspend fun createPasskey(context: Context, optionsJson: String): Result<String> {
        val activity = findActivity(context)
            ?: return Result.failure(IllegalStateException("Passkey prompt requires an active window"))
        return try {
            val cm = CredentialManager.create(activity)
            val req = CreatePublicKeyCredentialRequest(requestJson = optionsJson)
            val result = cm.createCredential(activity, req) as? CreatePublicKeyCredentialResponse
                ?: return Result.failure(IllegalStateException("Unexpected passkey credential response"))
            Result.success(result.registrationResponseJson)
        } catch (err: CreateCredentialException) {
            Result.failure(IllegalStateException(err.errorMessage?.toString() ?: "Passkey creation cancelled or unavailable on this device"))
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    suspend fun signInWithPasskey(context: Context, optionsJson: String): Result<String> {
        val activity = findActivity(context)
            ?: return Result.failure(IllegalStateException("Passkey sign-in requires an active window"))
        return try {
            val cm = CredentialManager.create(activity)
            val option = GetPublicKeyCredentialOption(requestJson = optionsJson)
            val req = GetCredentialRequest(listOf(option))
            val res = cm.getCredential(activity, req)
            val pkCred = res.credential as? PublicKeyCredential
                ?: return Result.failure(IllegalStateException("No passkey selected"))
            Result.success(pkCred.authenticationResponseJson)
        } catch (err: GetCredentialException) {
            Result.failure(IllegalStateException(err.errorMessage?.toString() ?: "No TrustDrop passkey found on this device"))
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    suspend fun signInWithGoogle(context: Context): Result<GoogleFirebaseSignInResult> {
        val activity = findActivity(context)
            ?: return Result.failure(IllegalStateException("Google Sign-In requires an active window"))
        return try {
            val cm = CredentialManager.create(activity)
            val serverClientId = resolveWebClientId(activity)
            val res = try {
                val googleIdOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(serverClientId)
                    .setAutoSelectEnabled(false)
                    .build()
                cm.getCredential(
                    activity,
                    GetCredentialRequest.Builder().addCredentialOption(googleIdOption).build(),
                )
            } catch (err: GetCredentialException) {
                if (err is GetCredentialCancellationException) throw err
                val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(serverClientId).build()
                cm.getCredential(
                    activity,
                    GetCredentialRequest.Builder().addCredentialOption(signInWithGoogleOption).build(),
                )
            }
            val cred = res.credential
            if (cred !is CustomCredential || cred.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                return Result.failure(IllegalStateException("Selected credential is not a Google account"))
            }
            val googleCred = GoogleIdTokenCredential.createFrom(cred.data)
            val authCred = GoogleAuthProvider.getCredential(googleCred.idToken, null)
            val authResult = FirebaseAuth.getInstance().signInWithCredential(authCred).awaitTask()
            val firebaseUser = authResult.user
                ?: return Result.failure(IllegalStateException("Firebase sign-in returned no user"))
            val tokenResult = firebaseUser.getIdToken(true).awaitTask()
            val firebaseIdToken = tokenResult.token
                ?: return Result.failure(IllegalStateException("Failed to obtain Firebase ID token"))
            Result.success(
                GoogleFirebaseSignInResult(
                    idToken = firebaseIdToken,
                    email = firebaseUser.email ?: googleCred.id,
                    displayName = firebaseUser.displayName ?: googleCred.displayName,
                ),
            )
        } catch (err: GetCredentialCancellationException) {
            Result.failure(IllegalStateException("Google Sign-In cancelled"))
        } catch (err: GetCredentialException) {
            val detail = err.errorMessage?.toString()?.takeIf { it.isNotBlank() }
                ?: err.type.substringAfterLast('.')
            Result.failure(IllegalStateException("Google Sign-In unavailable ($detail)"))
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    suspend fun signOutGoogle(context: Context?) {
        runCatching { FirebaseAuth.getInstance().signOut() }
        if (context != null) {
            runCatching {
                CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
            }
        }
    }
}
