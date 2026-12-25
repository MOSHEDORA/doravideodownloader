package com.cliptube.mobile.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.cliptube.mobile.data.AppSettings

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val settings = AppSettings(context)
            if (settings.autoStartOnBoot) {
                ClipTubeHostService.start(context)
            }
        }
    }
}
