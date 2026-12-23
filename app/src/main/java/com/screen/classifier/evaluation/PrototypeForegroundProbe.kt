package com.screen.classifier.evaluation

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import com.screen.classifier.classifier.LocalLlmBatchClassifier
import com.screen.classifier.classifier.LocalLlmModel
import com.screen.classifier.domain.ClassificationPrompt
import kotlinx.coroutines.delay
import java.io.File

/**
 * PROTOTYPE for #57, throwaway: does foreground work speed up an off-screen local LLM run?
 *
 * Switches are files in the app's files directory, so one build can compare both ways:
 * - proto_foreground: run as foreground work
 * - proto_delay_s: seconds to wait before the first text, to leave the app
 * - proto_soak_min: minutes to keep classifying after the run, without saving
 *
 * Read the results with: adb logcat -s Proto57
 */
class PrototypeForegroundProbe(private val worker: CoroutineWorker) {
    private val context = worker.applicationContext
    private val foreground = File(context.filesDir, "proto_foreground").exists()
    private var startedAt = 0L
    private var lastAt = 0L

    suspend fun start() {
        if (foreground) {
            // A refusal is a finding, so log it and let the run go on.
            runCatching { worker.setForeground(info("Starting", 0, 0)) }
                .onFailure { Log.e(TAG, "setForeground refused", it) }
        }
        val wait = number("proto_delay_s")
        Log.i(TAG, "start foreground=$foreground attempt=${worker.runAttemptCount} delay=${wait}s ${state()}")
        delay(wait * 1000)
        startedAt = SystemClock.elapsedRealtime()
        lastAt = startedAt
    }

    suspend fun onUnit(completed: Int, total: Int) {
        val now = SystemClock.elapsedRealtime()
        Log.i(TAG, "unit $completed/$total ${now - lastAt}ms total=${now - startedAt}ms ${state()}")
        lastAt = now
        if (foreground) {
            runCatching { worker.setForeground(info("$completed of $total texts", completed, total)) }
                .onFailure { Log.e(TAG, "progress update refused", it) }
        }
    }

    suspend fun soak(prompt: ClassificationPrompt, texts: List<String>, model: LocalLlmModel) {
        val minutes = number("proto_soak_min")
        if (minutes == 0L) return
        val begin = SystemClock.elapsedRealtime()
        var round = 0
        while (SystemClock.elapsedRealtime() - begin < minutes * 60_000) {
            val roundStart = SystemClock.elapsedRealtime()
            texts.forEach { LocalLlmBatchClassifier.classifyUnit(prompt.instructions, prompt.classes, it, model) }
            val now = SystemClock.elapsedRealtime()
            Log.i(TAG, "soak round ${++round} ${now - roundStart}ms elapsed=${(now - begin) / 1000}s ${state()}")
        }
        Log.i(TAG, "soak done")
    }

    private fun number(name: String): Long =
        File(context.filesDir, name).takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull() ?: 0L

    private fun state(): String {
        val cpuset = runCatching { File("/proc/self/cpuset").readText().trim() }.getOrDefault("?")
        val cores = runCatching {
            File("/proc/self/status").readLines().first { it.startsWith("Cpus_allowed_list") }.substringAfter(":").trim()
        }.getOrDefault("?")
        return "cpuset=$cpuset cores=$cores"
    }

    private fun info(text: String, completed: Int, total: Int): ForegroundInfo {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Classification (prototype)", NotificationManager.IMPORTANCE_LOW),
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Classifying (prototype #57)")
            .setContentText(text)
            .setProgress(total, completed, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (android.os.Build.VERSION.SDK_INT >= 34) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private companion object {
        const val TAG = "Proto57"
        const val CHANNEL = "prototype_57"
        const val NOTIFICATION_ID = 57
    }
}
