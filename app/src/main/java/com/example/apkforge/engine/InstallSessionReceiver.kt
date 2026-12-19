package com.example.apkforge.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.example.apkforge.UiError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

data class InstallSessionUiState(
    val sessionToken: String = "",
    val targetPackageName: String = "",
    val targetFilePath: String = "",
    val isInstalling: Boolean = false,
    val isCompleted: Boolean = false,
    val isSuccess: Boolean = false,
    val statusMessage: String = "",
    val error: UiError? = null,
    val pendingConfirmIntent: Intent? = null,
    val confirmLaunchFailed: Boolean = false
)

/**
 * Thread-safe install session bus connecting manifest-declared InstallSessionReceiver
 * with UI/Activity observers. Never calls startActivity() inside BroadcastReceiver.onReceive().
 */
object InstallSessionBus {
    private val listeners = ConcurrentHashMap<String, (isComplete: Boolean, success: Boolean, message: String) -> Unit>()

    private val _uiState = MutableStateFlow(InstallSessionUiState())
    val uiState: StateFlow<InstallSessionUiState> = _uiState.asStateFlow()

    fun beginSession(token: String, targetPackageName: String, targetFilePath: String) {
        _uiState.value = InstallSessionUiState(
            sessionToken = token,
            targetPackageName = targetPackageName,
            targetFilePath = targetFilePath,
            isInstalling = true,
            statusMessage = "Preparing Android package installer session..."
        )
    }

    fun registerListener(
        token: String,
        listener: (isComplete: Boolean, success: Boolean, message: String) -> Unit
    ) {
        listeners[token] = listener
    }

    fun unregisterListener(token: String) {
        listeners.remove(token)
    }

    fun consumePendingConfirmIntent() {
        if (_uiState.value.pendingConfirmIntent != null || _uiState.value.confirmLaunchFailed) {
            _uiState.value = _uiState.value.copy(
                pendingConfirmIntent = null,
                confirmLaunchFailed = false
            )
        }
    }

    fun setPendingConfirmForRetry(confirmIntent: Intent, targetPackageName: String, error: UiError) {
        _uiState.value = _uiState.value.copy(
            targetPackageName = targetPackageName.ifBlank { _uiState.value.targetPackageName },
            isInstalling = true,
            isCompleted = false,
            isSuccess = false,
            statusMessage = error.userMessage,
            error = error,
            pendingConfirmIntent = confirmIntent,
            confirmLaunchFailed = true
        )
    }

    fun clearState() {
        _uiState.value = InstallSessionUiState()
    }

    fun failSession(token: String, error: UiError) {
        listeners.remove(token)?.invoke(true, false, error.userMessage)
        _uiState.value = _uiState.value.copy(
            isInstalling = false,
            isCompleted = true,
            isSuccess = false,
            statusMessage = error.userMessage,
            error = error,
            pendingConfirmIntent = null
        )
    }

    fun dispatch(context: Context, intent: Intent) {
        val token = intent.getStringExtra(InstallSessionReceiver.EXTRA_SESSION_TOKEN) ?: return
        val callback = listeners[token]
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val statusMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    val waitMsg = context.getString(com.example.R.string.install_status_confirm)
                    _uiState.value = _uiState.value.copy(
                        sessionToken = token,
                        isInstalling = true,
                        isCompleted = false,
                        isSuccess = false,
                        statusMessage = waitMsg,
                        error = null,
                        pendingConfirmIntent = confirmIntent
                    )
                    callback?.invoke(false, true, waitMsg)
                } else {
                    listeners.remove(token)
                    val err = UiError(
                        userMessage = context.getString(com.example.R.string.err_install_missing_confirm),
                        technicalDetails = "STATUS_PENDING_USER_ACTION received without EXTRA_INTENT",
                        messageRes = com.example.R.string.err_install_missing_confirm
                    )
                    _uiState.value = _uiState.value.copy(
                        isInstalling = false,
                        isCompleted = true,
                        isSuccess = false,
                        statusMessage = err.userMessage,
                        error = err,
                        pendingConfirmIntent = null
                    )
                    callback?.invoke(true, false, err.userMessage)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                listeners.remove(token)
                val okMsg = context.getString(com.example.R.string.install_status_success)
                _uiState.value = _uiState.value.copy(
                    sessionToken = token,
                    isInstalling = false,
                    isCompleted = true,
                    isSuccess = true,
                    statusMessage = okMsg,
                    error = null,
                    pendingConfirmIntent = null
                )
                callback?.invoke(true, true, okMsg)
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                listeners.remove(token)
                val cancelMsg = context.getString(com.example.R.string.err_install_canceled)
                _uiState.value = _uiState.value.copy(
                    sessionToken = token,
                    isInstalling = false,
                    isCompleted = true,
                    isSuccess = false,
                    statusMessage = cancelMsg,
                    error = UiError(
                        userMessage = cancelMsg,
                        technicalDetails = "PackageInstaller status=$status msg=$statusMsg",
                        messageRes = com.example.R.string.err_install_canceled
                    ),
                    pendingConfirmIntent = null
                )
                callback?.invoke(true, false, cancelMsg)
            }
            else -> {
                listeners.remove(token)
                val explanation = PackageInstallerHelper.mapStatusAndErrorToExplanation(status, statusMsg)
                val err = UiError(
                    userMessage = explanation,
                    technicalDetails = "PackageInstaller status=$status rawMessage='$statusMsg'"
                )
                _uiState.value = _uiState.value.copy(
                    sessionToken = token,
                    isInstalling = false,
                    isCompleted = true,
                    isSuccess = false,
                    statusMessage = explanation,
                    error = err,
                    pendingConfirmIntent = null
                )
                callback?.invoke(true, false, explanation)
            }
        }
    }
}

/**
 * Manifest-registered receiver for PackageInstaller.Session callbacks.
 * Emits events into InstallSessionBus StateFlow without launching Activities from receiver context.
 */
class InstallSessionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_INSTALL_COMMIT = "com.example.apkforge.ACTION_INSTALL_COMMIT"
        const val EXTRA_SESSION_TOKEN = "extra_session_token"
    }

    override fun onReceive(context: Context, intent: Intent) {
        InstallSessionBus.dispatch(context, intent)
    }
}
