package com.velvet.app.core.data.repo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.velvet.app.core.data.model.UserProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "velvet_settings")

enum class Intensity { ROMANTIC, SPICY, EXPLICIT }

data class AppSettings(
    val onboardingDone: Boolean = false,
    val onboardingStep: Int = 0,
    val ageVerified: Boolean = false,
    val ageVerifiedAt: Long = 0,
    val termsAccepted: Boolean = false,
    // content
    val adultContent: Boolean = true,
    val intensity: Intensity = Intensity.EXPLICIT,
    val hideAdultCharacters: Boolean = false,
    val limits: List<String> = emptyList(),
    // chat
    val italicActions: Boolean = false,
    val quickReplies: Boolean = false,
    val spontaneousVoice: Boolean = true,
    val charactersKnowEachOther: Boolean = false,
    // notifications
    val proactiveMessages: Boolean = true,
    val quietStart: Int = 23,
    val quietEnd: Int = 8,
    val discreetNotifications: Boolean = true,
    // privacy
    val appLockEnabled: Boolean = false,
    val pinHash: String = "",
    val biometricUnlock: Boolean = false,
    val lockOnExit: Boolean = true,
    val autoLockSeconds: Int = 60,
    val blockScreenshots: Boolean = true,
    val decoyIcon: String = "default",
    // model
    val modelTier: String = "",
    val modelPath: String = "",
    val embedModelPath: String = "",
    val wifiOnly: Boolean = true,
    val contextOverride: Int = 0,
    val temperatureOffset: Float = 0f,
    val maxReplyTokens: Int = 220,
    val threads: Int = 0,
    val customModelUrl: String = "",
    val updateUrl: String = "",
    val lastUpdateCheck: Long = 0,
    // safety
    val safetyStrikes: Int = 0,
    val safetyCooldownUntil: Long = 0,
) {
    /** Adult content: on by default for age-verified users (can be switched off in Settings). */
    val adultAllowed: Boolean get() = ageVerified && adultContent
}

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }

    private object K {
        val onboardingDone = booleanPreferencesKey("onboarding_done")
        val onboardingStep = intPreferencesKey("onboarding_step")
        val ageVerified = booleanPreferencesKey("age_verified")
        val ageVerifiedAt = longPreferencesKey("age_verified_at")
        val terms = booleanPreferencesKey("terms")
        val adult = booleanPreferencesKey("adult")
        val intensity = stringPreferencesKey("intensity")
        val hideAdult = booleanPreferencesKey("hide_adult")
        val limits = stringPreferencesKey("limits")
        val italics = booleanPreferencesKey("italics")
        val quickReplies = booleanPreferencesKey("quick_replies")
        val spontVoice = booleanPreferencesKey("spont_voice")
        val knowEachOther = booleanPreferencesKey("know_each_other")
        val proactive = booleanPreferencesKey("proactive")
        val quietStart = intPreferencesKey("quiet_start")
        val quietEnd = intPreferencesKey("quiet_end")
        val discreet = booleanPreferencesKey("discreet")
        val appLock = booleanPreferencesKey("app_lock")
        val pinHash = stringPreferencesKey("pin_hash")
        val biometric = booleanPreferencesKey("biometric")
        val lockOnExit = booleanPreferencesKey("lock_on_exit")
        val autoLock = intPreferencesKey("auto_lock")
        val blockShots = booleanPreferencesKey("block_shots")
        val decoy = stringPreferencesKey("decoy")
        val tier = stringPreferencesKey("tier")
        val modelPath = stringPreferencesKey("model_path")
        val embedPath = stringPreferencesKey("embed_path")
        val wifiOnly = booleanPreferencesKey("wifi_only")
        val ctx = intPreferencesKey("ctx_override")
        val tempOffset = floatPreferencesKey("temp_offset")
        val maxTokens = intPreferencesKey("max_tokens")
        val threads = intPreferencesKey("threads")
        val customUrl = stringPreferencesKey("custom_url")
        val updateUrl = stringPreferencesKey("update_url")
        val lastUpdate = longPreferencesKey("last_update")
        val strikes = intPreferencesKey("strikes")
        val cooldown = longPreferencesKey("cooldown")
        val profile = stringPreferencesKey("profile")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { p ->
        AppSettings(
            onboardingDone = p[K.onboardingDone] ?: false,
            onboardingStep = p[K.onboardingStep] ?: 0,
            ageVerified = p[K.ageVerified] ?: false,
            ageVerifiedAt = p[K.ageVerifiedAt] ?: 0,
            termsAccepted = p[K.terms] ?: false,
            adultContent = p[K.adult] ?: true,
            intensity = runCatching { Intensity.valueOf(p[K.intensity] ?: "EXPLICIT") }.getOrDefault(Intensity.EXPLICIT),
            hideAdultCharacters = p[K.hideAdult] ?: false,
            limits = (p[K.limits] ?: "").split("\n").map { it.trim() }.filter { it.isNotEmpty() },
            italicActions = p[K.italics] ?: false,
            quickReplies = p[K.quickReplies] ?: false,
            spontaneousVoice = p[K.spontVoice] ?: true,
            charactersKnowEachOther = p[K.knowEachOther] ?: false,
            proactiveMessages = p[K.proactive] ?: true,
            quietStart = p[K.quietStart] ?: 23,
            quietEnd = p[K.quietEnd] ?: 8,
            discreetNotifications = p[K.discreet] ?: true,
            appLockEnabled = p[K.appLock] ?: false,
            pinHash = p[K.pinHash] ?: "",
            biometricUnlock = p[K.biometric] ?: false,
            lockOnExit = p[K.lockOnExit] ?: true,
            autoLockSeconds = p[K.autoLock] ?: 60,
            blockScreenshots = p[K.blockShots] ?: true,
            decoyIcon = p[K.decoy] ?: "default",
            modelTier = p[K.tier] ?: "",
            modelPath = p[K.modelPath] ?: "",
            embedModelPath = p[K.embedPath] ?: "",
            wifiOnly = p[K.wifiOnly] ?: true,
            contextOverride = p[K.ctx] ?: 0,
            temperatureOffset = p[K.tempOffset] ?: 0f,
            maxReplyTokens = p[K.maxTokens] ?: 220,
            threads = p[K.threads] ?: 0,
            customModelUrl = p[K.customUrl] ?: "",
            updateUrl = p[K.updateUrl] ?: "",
            lastUpdateCheck = p[K.lastUpdate] ?: 0,
            safetyStrikes = p[K.strikes] ?: 0,
            safetyCooldownUntil = p[K.cooldown] ?: 0,
        )
    }

    val profile: Flow<UserProfile> = context.dataStore.data.map { p ->
        p[K.profile]?.let { runCatching { json.decodeFromString(UserProfile.serializer(), it) }.getOrNull() } ?: UserProfile()
    }

    suspend fun current(): AppSettings = settings.first()
    suspend fun currentProfile(): UserProfile = profile.first()

    suspend fun saveProfile(p: UserProfile) = context.dataStore.edit { it[K.profile] = json.encodeToString(UserProfile.serializer(), p) }

    suspend fun setAgeVerified() = context.dataStore.edit {
        it[K.ageVerified] = true
        it[K.ageVerifiedAt] = System.currentTimeMillis()
        it[K.terms] = true
    }
    suspend fun setOnboardingDone() = context.dataStore.edit { it[K.onboardingDone] = true }
    suspend fun setOnboardingStep(step: Int) = context.dataStore.edit { it[K.onboardingStep] = step }
    suspend fun setAdult(on: Boolean) = context.dataStore.edit { it[K.adult] = on }
    suspend fun setIntensity(v: Intensity) = context.dataStore.edit { it[K.intensity] = v.name }
    suspend fun setHideAdult(v: Boolean) = context.dataStore.edit { it[K.hideAdult] = v }
    suspend fun setLimits(v: List<String>) = context.dataStore.edit { it[K.limits] = v.joinToString("\n") }
    suspend fun setItalics(v: Boolean) = context.dataStore.edit { it[K.italics] = v }
    suspend fun setQuickReplies(v: Boolean) = context.dataStore.edit { it[K.quickReplies] = v }
    suspend fun setSpontaneousVoice(v: Boolean) = context.dataStore.edit { it[K.spontVoice] = v }
    suspend fun setKnowEachOther(v: Boolean) = context.dataStore.edit { it[K.knowEachOther] = v }
    suspend fun setProactive(v: Boolean) = context.dataStore.edit { it[K.proactive] = v }
    suspend fun setQuietHours(start: Int, end: Int) = context.dataStore.edit { it[K.quietStart] = start; it[K.quietEnd] = end }
    suspend fun setDiscreet(v: Boolean) = context.dataStore.edit { it[K.discreet] = v }
    suspend fun setAppLock(enabled: Boolean, pinHash: String?) = context.dataStore.edit {
        it[K.appLock] = enabled
        if (pinHash != null) it[K.pinHash] = pinHash
        if (!enabled) { it[K.pinHash] = ""; it[K.biometric] = false }
    }
    suspend fun setBiometric(v: Boolean) = context.dataStore.edit { it[K.biometric] = v }
    suspend fun setLockOnExit(v: Boolean) = context.dataStore.edit { it[K.lockOnExit] = v }
    suspend fun setAutoLock(seconds: Int) = context.dataStore.edit { it[K.autoLock] = seconds }
    suspend fun setBlockScreenshots(v: Boolean) = context.dataStore.edit { it[K.blockShots] = v }
    suspend fun setDecoy(v: String) = context.dataStore.edit { it[K.decoy] = v }
    suspend fun setModel(tier: String, path: String) = context.dataStore.edit { it[K.tier] = tier; it[K.modelPath] = path }
    suspend fun setEmbedModel(path: String) = context.dataStore.edit { it[K.embedPath] = path }
    suspend fun setWifiOnly(v: Boolean) = context.dataStore.edit { it[K.wifiOnly] = v }
    suspend fun setContextOverride(v: Int) = context.dataStore.edit { it[K.ctx] = v }
    suspend fun setTemperatureOffset(v: Float) = context.dataStore.edit { it[K.tempOffset] = v }
    suspend fun setMaxTokens(v: Int) = context.dataStore.edit { it[K.maxTokens] = v }
    suspend fun setThreads(v: Int) = context.dataStore.edit { it[K.threads] = v }
    suspend fun setUpdateUrl(v: String) = context.dataStore.edit { it[K.updateUrl] = v.trim() }
    suspend fun setLastUpdateCheck(v: Long) = context.dataStore.edit { it[K.lastUpdate] = v }
    suspend fun setCustomUrl(v: String) = context.dataStore.edit { it[K.customUrl] = v }
    suspend fun recordStrike(now: Long) = context.dataStore.edit {
        val n = (it[K.strikes] ?: 0) + 1
        it[K.strikes] = n
        if (n >= 3) {
            it[K.cooldown] = now + 10 * 60_000L
            it[K.strikes] = 0
        }
    }
    suspend fun clearAll() = context.dataStore.edit { it.clear() }
}
