package com.velvet.app.feature.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velvet.app.core.data.model.UserProfile
import com.velvet.app.core.data.repo.Intensity
import com.velvet.app.core.data.repo.SettingsRepository
import com.velvet.app.core.security.PasswordCrypto
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.Period
import javax.inject.Inject

@HiltViewModel
class OnboardingViewModel @Inject constructor(private val settings: SettingsRepository) : ViewModel() {

    suspend fun onboarded(): Boolean = settings.settings.first().let { it.onboardingDone && it.ageVerified }

    /** Step to resume at, so leaving setup half-way never starts it over. */
    suspend fun resumeStep(): Int = settings.settings.first().let { s ->
        var step = s.onboardingStep
        if (step >= 2 && !s.ageVerified) step = 1
        if (step == 4 && s.appLockEnabled && s.pinHash.isNotBlank()) step = 5
        step
    }

    fun saveStep(step: Int) = viewModelScope.launch {
        settings.setOnboardingStep(step)
        // Reaching the model step means setup is complete; the download can finish later.
        if (step >= 5) settings.setOnboardingDone()
    }

    suspend fun hasPin(): Boolean = settings.settings.first().let { it.appLockEnabled && it.pinHash.isNotBlank() }

    /** Returns null if OK, or an error. Only "verified" + date are stored, never the birth date. */
    fun verifyAge(day: Int?, month: Int?, year: Int?, confirmed: Boolean): String? {
        if (day == null || month == null || year == null) return "Enter your full date of birth"
        val dob = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return "That date doesn't exist"
        if (dob.isAfter(LocalDate.now())) return "That date is in the future"
        val age = Period.between(dob, LocalDate.now()).years
        if (age < 18) return "Velvet is only for adults (18+)."
        if (age > 110) return "Please check the year"
        if (!confirmed) return "Please confirm you are 18+ and accept the terms"
        viewModelScope.launch { settings.setAgeVerified() }
        return null
    }

    fun saveProfile(p: UserProfile) = viewModelScope.launch { settings.saveProfile(p) }

    fun saveContent(adult: Boolean, intensity: Intensity) = viewModelScope.launch {
        settings.setAdult(adult)
        settings.setIntensity(intensity)
    }

    fun savePin(pin: String, biometric: Boolean) = viewModelScope.launch {
        settings.setAppLock(true, PasswordCrypto.hashPin(pin))
        settings.setBiometric(biometric)
    }

    fun finish(onDone: () -> Unit) = viewModelScope.launch {
        settings.setOnboardingDone()
        onDone()
    }
}
