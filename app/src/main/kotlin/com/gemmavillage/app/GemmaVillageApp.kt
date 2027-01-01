package com.gemmavillage.app

import android.app.Application
import android.content.Context
import com.gemmavillage.app.shelf.ShelfRepository
import com.gemmavillage.app.shelf.ShelfStore
import com.gemmavillage.app.world.ServiceState
import com.gemmavillage.app.world.WorldCoordinator
import com.gemmavillage.app.world.WorldRepository
import com.gemmavillage.core.world.WorldKind
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

class GemmaVillageApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val modelsDir: File = File(appContext.filesDir, "models").apply { mkdirs() }

    private val store = ShelfStore(File(appContext.filesDir, "shelf_state.json"))

    val shelf: ShelfRepository = ShelfRepository(appContext, modelsDir, store)

    val serviceState = MutableStateFlow(ServiceState())

    /** Every world is a sandbox world: one repository, one sandbox database. */
    val sandboxWorld: WorldCoordinator = WorldCoordinator(
        context = appContext,
        repo = WorldRepository(appContext, WorldKind.TEST, SANDBOX_DB),
        shelf = shelf,
        cacheDir = File(appContext.cacheDir, "litertlm"),
        onServiceStateChanged = ::publishService,
    )

    init {
        sandboxWorld.init()
    }

    fun onAppForeground() {
        sandboxWorld.onAppForeground()
    }

    @Synchronized
    fun publishService() {
        serviceState.value = sandboxWorld.serviceSnapshot() ?: ServiceState()
    }

    /** Called by the foreground service after a process restart so the sandbox world resumes its loop. */
    suspend fun restoreServiceWorlds() {
        sandboxWorld.restoreLoopForService()
    }

    /** Pauses the world shown in the notification from the notification Pause action. */
    fun pauseWorldFromNotification(worldKind: WorldKind?) {
        sandboxWorld.pause(NOTIFICATION_PAUSE_REASON)
    }

    companion object {
        /** Sandbox database; the old test-world file is kept so an existing sandbox world opens. */
        const val SANDBOX_DB = "village_test.db"
        private const val NOTIFICATION_PAUSE_REASON = "Paused from the notification."
    }
}
