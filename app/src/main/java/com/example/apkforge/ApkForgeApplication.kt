package com.example.apkforge

import android.app.Application
import android.content.Context
import androidx.annotation.StringRes
import com.example.R
import java.io.FileNotFoundException
import java.io.PrintWriter
import java.io.StringWriter
import kotlinx.coroutines.CancellationException

data class UiError(
    val userMessage: String,
    val technicalDetails: String,
    @StringRes val messageRes: Int? = null,
    val messageArgs: List<String> = emptyList()
) {
    fun resolveMessage(context: Context): String {
        val resId = messageRes ?: return userMessage
        return runCatching {
            if (messageArgs.isEmpty()) {
                context.getString(resId)
            } else {
                @Suppress("SpreadOperator")
                context.getString(resId, *messageArgs.toTypedArray())
            }
        }.getOrDefault(userMessage)
    }
}

fun Throwable.toUiError(
    fallbackMessage: String,
    @StringRes fallbackRes: Int? = null
): UiError {
    if (this is CancellationException) throw this

    var resolvedRes: Int? = null
    val userMsg = when (this) {
        is OutOfMemoryError -> {
            resolvedRes = R.string.err_oom
            "Out of memory while processing this package. Close other apps and try again."
        }
        is SecurityException -> {
            val lm = localizedMessage?.takeIf { it.isNotBlank() }
            if (lm != null) {
                lm
            } else {
                resolvedRes = R.string.err_security_denied
                "Permission denied by Android system."
            }
        }
        is FileNotFoundException -> {
            resolvedRes = R.string.err_file_not_found
            "Source or destination file could not be opened."
        }
        else -> {
            val lm = localizedMessage?.takeIf { it.isNotBlank() }
            if (lm != null) {
                lm
            } else {
                resolvedRes = fallbackRes
                fallbackMessage
            }
        }
    }

    val details = buildString {
        append(this@toUiError::class.java.simpleName)
        if (!message.isNullOrBlank()) {
            append(": ")
            append(message)
        }
        val sw = StringWriter()
        printStackTrace(PrintWriter(sw))
        val stack = sw.toString()
        if (stack.isNotBlank()) {
            append("\n\n")
            append(stack.take(3500))
        }
    }
    return UiError(
        userMessage = userMsg,
        technicalDetails = details,
        messageRes = resolvedRes
    )
}

class ApkForgeApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
    }
}
