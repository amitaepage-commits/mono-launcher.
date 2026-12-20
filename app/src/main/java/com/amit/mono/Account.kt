package com.amit.mono

import android.app.Activity
import android.content.Context
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.gms.tasks.Task
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import java.util.concurrent.Executor

/**
 * Mono accounts, on Firebase Authentication: Google, or email and password
 * with a verification link. Settings sync to the account (see [Sync]).
 * The account id (uid) is meant to become the RevenueCat app user id,
 * so premium follows the account.
 *
 * Everything still works when a build has no Firebase config
 * (no google-services.json): [ready] is false and the Account screen says so.
 */
object Account {

    /** Result of any account action: null on success, else a short message for the screen. */
    fun interface Done { fun done(error: String?) }

    private val main = Executor { r -> Handler(Looper.getMainLooper()).post(r) }

    /** True when this build has a Firebase project behind it. */
    fun ready(c: Context): Boolean = try { FirebaseApp.getApps(c).isNotEmpty() } catch (_: Exception) { false }

    private fun auth() = FirebaseAuth.getInstance()

    fun user(c: Context): FirebaseUser? = if (ready(c)) auth().currentUser else null

    fun isGoogle(u: FirebaseUser) = u.providerData.any { it.providerId == GoogleAuthProvider.PROVIDER_ID }

    /** Google accounts are verified by Google; email accounts need the link opened. */
    fun verified(u: FirebaseUser) = u.isEmailVerified || isGoogle(u)

    fun summary(c: Context): String {
        if (!ready(c)) return "Not set up in this build"
        val u = user(c) ?: return "Not signed in"
        return if (verified(u)) u.email ?: "Signed in" else "Check your email"
    }

    // ---------- Google ----------

    /** The OAuth web client id that google-services.json writes into resources, if any. */
    private fun webClientId(c: Context): String? {
        val id = c.resources.getIdentifier("default_web_client_id", "string", c.packageName)
        return if (id == 0) null else c.getString(id).takeIf { it.isNotBlank() }
    }

    fun googleReady(c: Context) = ready(c) && webClientId(c) != null

    /** Shows Google's account picker and returns a Firebase credential. */
    private fun googleCredential(act: Activity, got: (AuthCredential?, String?) -> Unit) {
        val clientId = webClientId(act) ?: return got(null, "Google sign-in isn't set up yet.")
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(clientId).build())
            .build()
        CredentialManager.create(act).getCredentialAsync(act, request, CancellationSignal(), main,
            object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                override fun onResult(result: GetCredentialResponse) {
                    val cred = result.credential
                    if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                        try {
                            val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                            got(GoogleAuthProvider.getCredential(token, null), null)
                        } catch (_: Exception) {
                            got(null, "Google sign-in didn't work. Try again.")
                        }
                    } else got(null, "Google sign-in didn't work. Try again.")
                }

                override fun onError(e: GetCredentialException) = when (e) {
                    is GetCredentialCancellationException -> got(null, "")
                    is NoCredentialException -> got(null, "No Google account on this phone.")
                    else -> got(null, "Google sign-in didn't work. Try again.")
                }
            })
    }

    fun signInGoogle(act: Activity, done: Done) {
        googleCredential(act) { cred, err ->
            if (cred == null) return@googleCredential done.done(err)
            auth().signInWithCredential(cred).finish(done) { onSignedIn(act) }
        }
    }

    // ---------- Email ----------

    fun signInEmail(c: Context, email: String, password: String, done: Done) {
        auth().signInWithEmailAndPassword(email.trim(), password).finish(done) { onSignedIn(c) }
    }

    fun createEmail(c: Context, email: String, password: String, done: Done) {
        auth().createUserWithEmailAndPassword(email.trim(), password).finish(done) {
            onSignedIn(c)
            it.user?.sendEmailVerification()
        }
    }

    fun resendVerification(done: Done) {
        val u = auth().currentUser ?: return done.done("Sign in first.")
        u.sendEmailVerification().finish(done)
    }

    /** Asks the server whether the link was opened. */
    fun refresh(done: Done) {
        val u = auth().currentUser ?: return done.done(null)
        u.reload().finish(done)
    }

    fun resetPassword(email: String, done: Done) {
        auth().sendPasswordResetEmail(email.trim()).finish(done)
    }

    // ---------- Sign out and delete ----------

    fun signOut(c: Context) {
        if (!ready(c)) return
        auth().signOut()
        onSignedOut(c)
        try {
            CredentialManager.create(c).clearCredentialStateAsync(ClearCredentialStateRequest(), CancellationSignal(), main,
                object : CredentialManagerCallback<Void?, ClearCredentialException> {
                    override fun onResult(result: Void?) {}
                    override fun onError(e: ClearCredentialException) {}
                })
        } catch (_: Exception) {}
    }

    /**
     * Deletes the account for good (Google Play requires this inside the app).
     * Firebase wants a fresh sign-in first; [password] is used for email accounts,
     * Google accounts get the account picker again.
     */
    fun delete(act: Activity, password: String?, done: Done) {
        val u = auth().currentUser ?: return done.done(null)
        val reauthed = { t: Task<*> ->
            if (t.isSuccessful) deleteNow(act, u, done) else done.done(message(t.exception))
        }
        if (isGoogle(u)) {
            googleCredential(act) { cred, err ->
                if (cred == null) return@googleCredential done.done(err)
                u.reauthenticate(cred).addOnCompleteListener { reauthed(it) }
            }
        } else {
            val email = u.email ?: return done.done("This account has no email.")
            if (password.isNullOrEmpty()) return done.done("Enter your password.")
            u.reauthenticate(EmailAuthProvider.getCredential(email, password)).addOnCompleteListener { reauthed(it) }
        }
    }

    private fun deleteNow(c: Context, u: FirebaseUser, done: Done) {
        // The synced settings go first, while the account can still reach them.
        Sync.deleteRemote(u.uid) { err ->
            if (err != null) done.done(message(err)) else deleteUser(c, u, done)
        }
    }

    private fun deleteUser(c: Context, u: FirebaseUser, done: Done) {
        u.delete().addOnCompleteListener { t ->
            if (t.isSuccessful) {
                signOut(c)
                done.done(null)
            } else done.done(message(t.exception))
        }
    }

    // ---------- Hooks ----------

    private fun onSignedIn(c: Context) {
        Sync.pull(c)
        // When RevenueCat is added: Purchases.sharedInstance.logIn(uid) so premium follows the account.
    }

    private fun onSignedOut(c: Context) {
        Sync.forget(c)
        // When RevenueCat is added: Purchases.sharedInstance.logOut().
    }

    // ---------- Errors ----------

    private fun <T> Task<T>.finish(done: Done, then: (T) -> Unit = {}) {
        addOnCompleteListener { t ->
            if (t.isSuccessful) {
                try { then(t.result) } catch (_: Exception) {}
                done.done(null)
            } else done.done(message(t.exception))
        }
    }

    fun message(e: Exception?): String = if (e is FirebaseAuthException && e.errorCode == "ERROR_USER_MISMATCH")
        "That's a different account. Pick the one you signed in with."
    else when (e) {
        is FirebaseNetworkException -> "No internet. Try again when you're online."
        is FirebaseTooManyRequestsException -> "Too many tries. Wait a few minutes."
        is FirebaseAuthWeakPasswordException -> "Use at least 8 characters."
        is FirebaseAuthUserCollisionException -> "There's already an account with this email. Sign in instead."
        is FirebaseAuthRecentLoginRequiredException -> "Sign in again, then try once more."
        is FirebaseAuthInvalidUserException -> "No account with this email."
        is FirebaseAuthInvalidCredentialsException ->
            if (e.errorCode == "ERROR_INVALID_EMAIL") "That email doesn't look right." else "Wrong email or password."
        else -> "Something went wrong. Try again."
    }
}
