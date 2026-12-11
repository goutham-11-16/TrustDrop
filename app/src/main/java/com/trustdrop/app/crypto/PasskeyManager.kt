package com.trustdrop.app.crypto

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialException

/**
 * Wraps AndroidX [CredentialManager] for 1-tap Passkey creation & restore across reinstalls.
 */
object PasskeyManager {

    private fun findActivity(context: Context): Activity? {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur
            cur = cur.baseContext
        }
        return null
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
}
