package com.velvet.app.core.chat

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * Safety net for replies. Scheduled whenever he sends something. If Android (or a phone
 * maker's battery saver) killed the app before she answered, WorkManager starts the app again
 * in the background and this job finishes the unanswered replies; they then arrive as normal
 * notifications. If everything already finished, it does nothing.
 */
@HiltWorker
class ReplyResumeWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val controller: ChatController,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!controller.anyBusy()) {
            controller.resumePending()
            delay(1500)
        }
        controller.awaitIdle(maxMs = 8 * 60_000L)
        if (controller.anyBusy()) schedule(applicationContext)
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val req = OneTimeWorkRequestBuilder<ReplyResumeWorker>()
                .setInitialDelay(90, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("reply-resume", ExistingWorkPolicy.REPLACE, req)
        }
    }
}
