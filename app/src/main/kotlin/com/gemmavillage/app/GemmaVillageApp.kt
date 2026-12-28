package com.gemmavillage.app

import android.app.Application
import android.content.Context
import com.gemmavillage.app.bench.BenchCoordinator
import com.gemmavillage.app.bench.DeviceMetrics
import com.gemmavillage.app.shelf.ShelfRepository
import com.gemmavillage.app.shelf.ShelfStore
import com.gemmavillage.app.world.ServiceState
import com.gemmavillage.app.world.selectServiceState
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

    private val deviceMetrics = DeviceMetrics(appContext)

    val bench: BenchCoordinator = BenchCoordinator(
        context = appContext,
        modelsDir = modelsDir,
        metrics = deviceMetrics,
        onRecord = { runs -> shelf.recordBenchRuns(runs) },
    )

    val serviceState = MutableStateFlow(ServiceState())
    private var serviceWorld: WorldKind? = null

    /** Living world: its own database, normal clock only. */
    val livingWorld: WorldCoordinator = WorldCoordinator(
        context = appContext,
        repo = WorldRepository(appContext, WorldKind.LIVING, LIVING_DB),
        shelf = shelf,
        cacheDir = File(appContext.cacheDir, "litertlm"),
        onServiceStateChanged = ::publishService,
    )

    /** Debug test worlds: separate database and fast clock. Absent in release builds. */
    val testWorld: WorldCoordinator? = if (BuildConfig.DEBUG) {
        WorldCoordinator(
            context = appContext,
            repo = WorldRepository(appContext, WorldKind.TEST, TEST_DB),
            shelf = shelf,
            cacheDir = File(appContext.cacheDir, "litertlm_test"),
            onServiceStateChanged = ::publishService,
        )
    } else {
        null
    }

    init {
        livingWorld.init()
        testWorld?.init()
    }

    fun coordinatorFor(testMode: Boolean): WorldCoordinator =
        if (testMode && testWorld != null) testWorld else livingWorld

    fun onAppForeground() {
        livingWorld.onAppForeground()
        testWorld?.onAppForeground()
    }

    @Synchronized
    fun publishService() {
        val living = livingWorld.serviceSnapshot()
        val test = testWorld?.serviceSnapshot()
        val chosen = selectServiceState(living, test, serviceWorld)
        serviceWorld = chosen?.worldKind
        serviceState.value = chosen ?: ServiceState()
    }

    /** Called by the foreground service after a process restart so active worlds resume their loop. */
    suspend fun restoreServiceWorlds() {
        livingWorld.restoreLoopForService()
        testWorld?.restoreLoopForService()
    }

    /** Pauses the world shown in the notification from the notification Pause action. */
    fun pauseWorldFromNotification(worldKind: WorldKind?) {
        val coordinator = when (worldKind ?: serviceState.value.worldKind) {
            WorldKind.TEST -> testWorld ?: livingWorld
            WorldKind.LIVING -> livingWorld
            null -> livingWorld
        }
        coordinator.pause(NOTIFICATION_PAUSE_REASON)
    }

    companion object {
        const val LIVING_DB = "village_living.db"
        const val TEST_DB = "village_test.db"
        private const val NOTIFICATION_PAUSE_REASON = "Paused from the notification."
    }
}
