package com.btcminer.android.mining

import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import com.btcminer.android.R

/**
 * Minimal black screen while performance profiling runs so OEMs that freeze background CPU
 * threads when the display is off still schedule miners. Started/stopped by [MiningForegroundService].
 */
class ProfilingKeepScreenActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == ACTION_STOP) {
            finish()
            return
        }
        setContentView(R.layout.activity_profiling_keep_screen)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_STOP) {
            finish()
        }
    }

    companion object {
        const val ACTION_STOP = "com.btcminer.android.mining.PROFILING_KEEP_SCREEN_STOP"
    }
}