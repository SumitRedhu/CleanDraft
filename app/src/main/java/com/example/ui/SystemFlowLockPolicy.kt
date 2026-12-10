package com.example.ui

class SystemFlowLockPolicy {

    @Volatile
    private var suppressNextBackgroundLock = false

    @Volatile
    private var pausedSinceSystemFlow = false

    @Volatile
    private var systemFlowMarkedAtMs = 0L

    @Volatile
    private var backgroundedWithSuppressedLock = false

    @Volatile
    private var backgroundedAtMs = 0L

    @Synchronized
    fun markSystemFlowActive(nowMs: Long = System.currentTimeMillis()) {
        suppressNextBackgroundLock = true
        pausedSinceSystemFlow = false
        systemFlowMarkedAtMs = nowMs
    }

    @Synchronized
    fun onActivityPaused() {
        if (suppressNextBackgroundLock) {
            pausedSinceSystemFlow = true
        }
    }

    @Synchronized
    fun onActivityResumed() {
        if (suppressNextBackgroundLock && pausedSinceSystemFlow && !backgroundedWithSuppressedLock) {
            clearSystemFlowActive()
        }
    }

    @Synchronized
    fun clearSystemFlowActive() {
        suppressNextBackgroundLock = false
        pausedSinceSystemFlow = false
        systemFlowMarkedAtMs = 0L
    }

    /**
     * Returns true when the app should immediately lock and purge in-memory session passwords.
     */
    @Synchronized
    fun onAppBackgrounded(
        biometricLockEnabled: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val elapsedSinceMark = nowMs - systemFlowMarkedAtMs
        val withinLaunchWindow = suppressNextBackgroundLock &&
            systemFlowMarkedAtMs > 0L &&
            elapsedSinceMark in 0L..MAX_SYSTEM_FLOW_LAUNCH_WINDOW_MS

        if (withinLaunchWindow) {
            backgroundedWithSuppressedLock = true
            backgroundedAtMs = nowMs
            return false
        }

        clearSystemFlowActive()
        backgroundedWithSuppressedLock = false
        backgroundedAtMs = 0L
        return biometricLockEnabled
    }

    /**
     * Returns true when returning from an external system flow that exceeded the grace period.
     */
    @Synchronized
    fun onAppForegrounded(
        biometricLockEnabled: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val elapsedInBackground = if (backgroundedAtMs > 0L) {
            nowMs - backgroundedAtMs
        } else {
            0L
        }
        val exceededGrace = backgroundedWithSuppressedLock &&
            (elapsedInBackground > MAX_SYSTEM_FLOW_GRACE_MS || elapsedInBackground < 0L)

        clearSystemFlowActive()
        backgroundedWithSuppressedLock = false
        backgroundedAtMs = 0L
        return exceededGrace && biometricLockEnabled
    }

    companion object {
        const val MAX_SYSTEM_FLOW_LAUNCH_WINDOW_MS = 10_000L
        const val MAX_SYSTEM_FLOW_GRACE_MS = 90_000L
    }
}
