package com.velvet.app.core.chat

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.velvet.app.core.data.repo.CharacterRepository
import com.velvet.app.core.data.repo.ChatRepository
import com.velvet.app.core.llm.LlmEngine
import com.velvet.app.core.llm.ModelManager
import com.velvet.app.core.llm.ReplyGenerator
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * While the phone is charging and the app is closed, reads every character (her instructions
 * and your chat so far) into the model and saves the result to a file. Then the first message
 * to any of them doesn't have to wait for that long read. Works through the list a few at a
 * time (Android limits background jobs to ~10 minutes) and continues next time.
 */
@HiltWorker
class WarmUpWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val characters: CharacterRepository,
    private val chats: ChatRepository,
    private val generator: ReplyGenerator,
    private val engine: LlmEngine,
    private val models: ModelManager,
    private val controller: ChatController,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!models.hasChatModel()) return Result.success()
        val start = System.currentTimeMillis()
        val states = chats.observeStates().first().associateBy { it.characterId }
        // Characters he talks to most come first, then favourites, then everyone else.
        val order = characters.visible.first().sortedWith(
            compareByDescending<com.velvet.app.core.data.model.Persona> { states[it.id]?.lastInteraction ?: 0L }
                .thenByDescending { states[it.id]?.favourite == true }
        )
        for (p in order) {
            if (System.currentTimeMillis() - start > 8 * 60_000L || isStopped) break
            if (inForeground() || controller.anyBusy()) break
            if (!models.ensureLoaded()) break
            if (engine.hasCheckpoint(p.id)) continue
            runCatching { generator.prefill(p) }
        }
        engine.saveCheckpoint()
        return Result.success()
    }

    private suspend fun inForeground() = withContext(Dispatchers.Main) {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<WarmUpWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("warm-up", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
