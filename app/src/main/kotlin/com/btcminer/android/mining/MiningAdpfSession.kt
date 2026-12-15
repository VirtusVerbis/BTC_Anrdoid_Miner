package com.btcminer.android.mining

import android.content.Context
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import com.btcminer.android.AppLog
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wraps [android.os.PerformanceHintManager] for mining worker threads (API 31+).
 * Session is created on the first registered worker TID.
 */
class MiningAdpfSession(context: Context) {

    private val appContext = context.applicationContext
    private val enabled = AtomicBoolean(false)

    @RequiresApi(Build.VERSION_CODES.S)
    private class Api31Session(private val appContext: Context) {
        private var session: android.os.PerformanceHintManager.Session? = null
        private val threadIds = LinkedHashSet<Int>()

        fun ensureSessionWithThread(tid: Int): Boolean {
            if (!threadIds.add(tid)) {
                return session != null
            }
            if (session != null) {
                try {
                    session?.setThreads(threadIds.toIntArray())
                    AppLog.d(LOG_TAG) { "setThreads ok threadCount=${threadIds.size}" }
                } catch (e: Exception) {
                    AppLog.e(LOG_TAG) { "setThreads failed: ${e.message}" }
                }
                return true
            }
            val hintManager = appContext.getSystemService(android.os.PerformanceHintManager::class.java)
            if (hintManager == null) {
                AppLog.e(LOG_TAG) { "PerformanceHintManager unavailable" }
                return false
            }
            session = try {
                hintManager.createHintSession(intArrayOf(tid), TARGET_DURATION_NANOS)
            } catch (e: Exception) {
                AppLog.e(LOG_TAG) { "createHintSession failed: ${e.message}" }
                null
            }
            if (session != null) {
                AppLog.d(LOG_TAG) {
                    "ADPF session open targetNs=$TARGET_DURATION_NANOS seedTid=$tid"
                }
            }
            return session != null
        }

        fun reportWorkDuration(actualNanos: Long) {
            val s = session ?: return
            if (actualNanos <= 0L) {
                AppLog.e(LOG_TAG) {
                    "reportActualWorkDuration skipped: durationNs=$actualNanos (must be positive)"
                }
                return
            }
            try {
                s.reportActualWorkDuration(actualNanos)
            } catch (e: Exception) {
                AppLog.e(LOG_TAG) { "reportActualWorkDuration failed: ${e.message}" }
            }
        }

        fun close() {
            session?.let {
                try {
                    it.close()
                } catch (e: Exception) {
                    AppLog.e(LOG_TAG) { "hint session close failed: ${e.message}" }
                }
            }
            session = null
            threadIds.clear()
            AppLog.d(LOG_TAG) { "ADPF session closed" }
        }
    }

    @Volatile
    private var api31: Api31Session? = null

    fun setEnabled(adpfEnabled: Boolean) {
        enabled.set(adpfEnabled)
        if (!adpfEnabled) {
            close()
        }
    }

    val bridge: PerformanceHintBridge = object : PerformanceHintBridge {
        override fun registerWorkerThread() {
            if (!enabled.get()) return
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
            val holder = api31 ?: Api31Session(appContext).also { api31 = it }
            holder.ensureSessionWithThread(Process.myTid())
        }

        override fun reportWorkCompleted(durationNanos: Long) {
            if (!enabled.get()) return
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
            api31?.reportWorkDuration(durationNanos)
        }
    }

    fun close() {
        enabled.set(false)
        api31?.close()
        api31 = null
    }

    companion object {
        private const val LOG_TAG = "MiningAdpf"
        private const val TARGET_DURATION_NANOS = 12_000_000L
    }
}