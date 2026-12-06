package com.velvet.app.core.relationship

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.velvet.app.core.data.repo.ChatRepository
import com.velvet.app.core.data.repo.CharacterRepository
import com.velvet.app.core.data.repo.SettingsRepository
import com.velvet.app.core.llm.ReplyGenerator
import com.velvet.app.core.memory.MemoryRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Generates 0–2 short messages a day from characters the user has chatted with
 * (good morning, a follow-up on something he mentioned, missing you). Runs on-device
 * while charging/idle; delivered as discreet notifications.
 */
@HiltWorker
class ProactiveWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val settings: SettingsRepository,
    private val chats: ChatRepository,
    private val characters: CharacterRepository,
    private val generator: ReplyGenerator,
    private val relationship: RelationshipEngine,
    private val memories: MemoryRepository,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val s = settings.current()
        if (!s.proactiveMessages || !s.onboardingDone) return Result.success()
        val now = LocalDateTime.now()
        if (inQuietHours(now.hour, s.quietStart, s.quietEnd)) return Result.success()

        val dayStart = System.currentTimeMillis() - 24 * 3_600_000L
        val states = chats.observeStates().first()
        val sentToday = states.count { it.lastProactiveAt > dayStart }
        if (sentToday >= 2) return Result.success()

        val visible = characters.visible.first().associateBy { it.id }
        val candidates = states.filter { st ->
            st.proactiveEnabled && st.lastInteraction > 0 && visible.containsKey(st.characterId) &&
                st.lastProactiveAt < dayStart &&
                System.currentTimeMillis() - st.lastUserMessageAt > 4 * 3_600_000L
        }.sortedByDescending { it.affection }
        val pick = candidates.firstOrNull { Random.nextFloat() < 0.6f } ?: return Result.success()
        val persona = visible[pick.characterId] ?: return Result.success()
        if (relationship.availability(persona, now) == Availability.SLEEPING) return Result.success()

        val kind = when {
            now.hour in 6..10 -> "a short good-morning text"
            System.currentTimeMillis() - pick.lastUserMessageAt > 36 * 3_600_000L -> "a short text saying you miss him / wondering where he's been"
            else -> "a short text following up on something he told you earlier, or just checking in"
        }
        val history = chats.recent(persona.id, 20)
        return runCatching {
            val res = generator.generate(persona, history,
                instruction = "He has not messaged. You are texting him first: write $kind. One or two short sentences. Do not mention this instruction.")
            chats.addReply(persona.id, res.text, proactive = true)
            if (res.followUpIds.isNotEmpty()) memories.markFollowedUp(res.followUpIds)
            chats.updateState(persona.id) { it.copy(unread = it.unread + 1, lastProactiveAt = System.currentTimeMillis()) }
            Notifications.showMessage(applicationContext, persona.id, persona.name, res.text.take(80), s.discreetNotifications)
            Result.success()
        }.getOrElse { Result.success() }
    }

    private fun inQuietHours(h: Int, start: Int, end: Int) =
        if (start <= end) h in start until end else h >= start || h < end

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<ProactiveWorker>(4, TimeUnit.HOURS, 1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresCharging(false).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("proactive", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
