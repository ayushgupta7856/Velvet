package com.velvet.app.app

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.velvet.app.app.navigation.VelvetNavHost
import com.velvet.app.app.theme.VelvetTheme
import com.velvet.app.core.data.repo.SettingsRepository
import com.velvet.app.core.relationship.Notifications
import com.velvet.app.core.security.AppLock
import com.velvet.app.feature.settings.LockScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var appLock: AppLock

    /** Character to open from a notification tap. */
    private val pendingCharacter = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingCharacter.value = intent?.getStringExtra(Notifications.EXTRA_CHARACTER)

        lifecycleScope.launch {
            settings.settings.map { it.blockScreenshots }.distinctUntilChanged().collect { block ->
                if (block) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }

        setContent {
            VelvetTheme {
                val locked by appLock.locked.collectAsState()
                val s by settings.settings.collectAsState(initial = null)
                if (locked) {
                    LockScreen(
                        biometricAvailable = s?.biometricUnlock == true && canUseBiometric(),
                        onBiometric = { showBiometric() },
                    )
                } else {
                    val openChar by pendingCharacter.collectAsState()
                    VelvetNavHost(openCharacter = openChar, onCharacterOpened = { pendingCharacter.value = null })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(Notifications.EXTRA_CHARACTER)?.let { pendingCharacter.value = it }
    }

    private fun canUseBiometric() = BiometricManager.from(this)
        .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS

    fun showBiometric() {
        if (!canUseBiometric()) return
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                appLock.unlockByBiometric()
            }
        })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock")
                .setNegativeButtonText("Use PIN")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                .build()
        )
    }
}
