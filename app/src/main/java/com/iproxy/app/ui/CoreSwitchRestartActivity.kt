package com.iproxy.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process

/** 在独立进程中重启主进程，避免 Xray 与 sing-box 的 Go 运行时留在同一进程。 */
class CoreSwitchRestartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val previousPid = intent.getIntExtra(EXTRA_PREVIOUS_PID, -1)
        val handler = Handler(Looper.getMainLooper())
        handler.postDelayed({
            if (previousPid > 0 && previousPid != Process.myPid()) {
                Process.killProcess(previousPid)
            }
            handler.postDelayed({
                startActivity(Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                })
                finish()
            }, 350L)
        }, 650L)
    }

    companion object {
        private const val EXTRA_PREVIOUS_PID = "previous_pid"

        fun restart(context: Context) {
            context.startActivity(Intent(context, CoreSwitchRestartActivity::class.java).apply {
                putExtra(EXTRA_PREVIOUS_PID, Process.myPid())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
        }
    }
}
