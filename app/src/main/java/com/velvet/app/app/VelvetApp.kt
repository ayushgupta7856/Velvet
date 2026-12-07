package com.velvet.app.app

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.velvet.app.core.llm.ModelManager
import com.velvet.app.core.relationship.Notifications
import com.velvet.app.core.relationship.ProactiveWorker
import com.velvet.app.core.security.AppLock
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class VelvetApp : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var modelManager: ModelManager
    @Inject lateinit var appLock: AppLock
    @Inject lateinit var chatController: com.velvet.app.core.chat.ChatController

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
        modelManager.init()
        appLock.init()
        ProactiveWorker.schedule(this)
        // Finish replies that were interrupted when the app was closed.
        chatController.resumePending()
        // Read characters into the model ahead of time while charging (faster first replies).
        com.velvet.app.core.chat.WarmUpWorker.schedule(this)
    }
}
