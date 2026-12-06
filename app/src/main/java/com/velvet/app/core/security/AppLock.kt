package com.velvet.app.core.security

import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.velvet.app.core.data.repo.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Singleton

/** PIN / biometric app lock with auto-lock after time in background. */
@Singleton
class AppLock @Inject constructor(private val settings: SettingsRepository) : DefaultLifecycleObserver {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _locked = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()
    private var backgroundAt = 0L

    fun init() {
        _locked.value = runBlocking { settings.current().let { it.appLockEnabled && it.pinHash.isNotBlank() } }
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
    }

    override fun onStop(owner: LifecycleOwner) {
        backgroundAt = SystemClock.elapsedRealtime()
    }

    override fun onStart(owner: LifecycleOwner) {
        if (backgroundAt == 0L) return
        val away = (SystemClock.elapsedRealtime() - backgroundAt) / 1000
        scope.launch {
            val s = settings.current()
            if (s.appLockEnabled && s.pinHash.isNotBlank() && (s.lockOnExit || away >= s.autoLockSeconds)) {
                _locked.value = true
            }
        }
    }

    suspend fun tryPin(pin: String): Boolean {
        val ok = PasswordCrypto.verifyPin(pin, settings.current().pinHash)
        if (ok) _locked.value = false
        return ok
    }

    fun unlockByBiometric() { _locked.value = false }
}
