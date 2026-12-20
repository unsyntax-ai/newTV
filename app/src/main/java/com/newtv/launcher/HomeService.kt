package com.newtv.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/** Opens NewTV at boot and whenever the built-in home screen comes to the front. */
class HomeService : AccessibilityService() {
    private var stockHomes = emptySet<String>()

    override fun onServiceConnected() {
        // Settings apps also register a fallback "home"; never redirect those.
        stockHomes = packageManager
            .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName }
            .filter { it != packageName && !it.contains("settings") }
            .toSet()
        openNewTv()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName?.toString() in stockHomes) openNewTv()
    }

    override fun onInterrupt() {}

    private fun openNewTv() =
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
