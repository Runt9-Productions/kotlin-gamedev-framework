package com.runt9.kgdf.ui

import com.badlogic.gdx.Application
import com.badlogic.gdx.Gdx
import com.badlogic.gdx.Graphics
import com.badlogic.gdx.Input
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Files
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.utils.GdxNativesLoader
import com.badlogic.gdx.utils.viewport.FitViewport
import com.kotcrab.vis.ui.VisUI
import com.runt9.kgdf.asset.SkinLoader
import com.runt9.kgdf.event.EventBus
import com.runt9.kgdf.event.enqueueShowDialog
import com.runt9.kgdf.game.GameConfig
import com.runt9.kgdf.inject.Injector
import com.runt9.kgdf.log.LogLevel
import com.runt9.kgdf.settings.PlayerSettings
import com.runt9.kgdf.settings.PlayerSettingsConfig
import com.runt9.kgdf.settings.SettingsStore
import com.runt9.kgdf.testsupport.TestAsyncFactory
import com.runt9.kgdf.testsupport.stub
import com.runt9.kgdf.ui.controller.DialogController
import com.runt9.kgdf.ui.core.BasicStage
import com.runt9.kgdf.ui.view.DialogView
import com.runt9.kgdf.ui.viewModel.ViewModel
import com.runt9.kgdf.ui.viewModel.emptyViewModel
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.serialization.Serializable
import ktx.assets.async.AssetStorage
import ktx.async.KtxAsync
import ktx.inject.Context
import ktx.scene2d.KTable
import java.nio.IntBuffer
import java.nio.file.Files
import java.nio.file.Path

/** Every dialog built, in order. Sent as a request's data, which is how a dialog's constructor receives it. */
class BuiltDialogs {
    val dialogs = mutableListOf<PrimaryDialogController>()
}

open class PrimaryDialogController(built: BuiltDialogs) : DialogController() {
    override val vm = emptyViewModel()
    override val view: DialogView by lazy { EmptyDialogView(this, vm) }
    var isDisposed = false
        private set

    init {
        built.dialogs += this
    }

    override fun dispose() {
        super.dispose()
        isDisposed = true
    }
}

class SubclassedDialogController(built: BuiltDialogs) : PrimaryDialogController(built)

/** Only the first one built throws, once its view is already on the stage. */
class FirstShowThrowsDialogController(built: BuiltDialogs) : PrimaryDialogController(built) {
    override val view: DialogView by lazy {
        object : EmptyDialogView(this, vm) {
            override fun init() = check(built.dialogs.size > 1) { "deliberate first show failure" }
        }
    }
}

open class EmptyDialogView(controller: DialogController, override val vm: ViewModel) : DialogView(controller, "") {
    override val widthScale = 0.5f
    override val heightScale = 0.5f

    override fun KTable.initContentTable() = Unit
    override fun KTable.initButtons() = Unit
}

@Serializable
private class FixedSettings : PlayerSettings() {
    override val fullscreen = false
    override val vsync = false
    override val minLogLevel = LogLevel.ERROR
    override val resolution = Resolution(1280, 720, 60)
    override val uiScale = 1f
    override val mainVolume = 0f
    override val soundVolume = 0f
    override val musicVolume = 0f
    override val usageData = false
}

private class FixedSettingsStore(gameConfig: GameConfig) :
    SettingsStore<FixedSettings>(gameConfig, FixedSettings.serializer(), FixedSettings())

/** Hands out buffers and shaders that work as far as libGDX can tell, without which a stage cannot build its batch. */
private class BatchAcceptingGl : GL20 by stub<GL20>() {
    override fun glGenBuffer() = 1
    override fun glCreateShader(type: Int) = 1
    override fun glCreateProgram() = 1

    override fun glGetShaderiv(shader: Int, pname: Int, params: IntBuffer) {
        if (pname == GL20.GL_COMPILE_STATUS) params.put(0, GL20.GL_TRUE)
    }

    override fun glGetProgramiv(program: Int, pname: Int, params: IntBuffer) {
        if (pname == GL20.GL_LINK_STATUS) params.put(0, GL20.GL_TRUE)
    }
}

class DialogManagerTest : FunSpec({
    lateinit var gameDataPath: Path
    lateinit var scheduler: TestCoroutineScheduler
    lateinit var bus: EventBus
    lateinit var stage: BasicStage
    lateinit var built: BuiltDialogs

    beforeSpec { GdxNativesLoader.load() }

    beforeTest {
        Gdx.files = Lwjgl3Files()
        Gdx.app = stub<Application> { method, args ->
            if (method == "postRunnable") (args.single() as Runnable).run()
        }
        // A width of 0 is a minimized window, for which the stage skips regenerating the skin's fonts.
        Gdx.graphics = stub<Graphics>()
        Gdx.gl20 = BatchAcceptingGl()
        Gdx.gl = Gdx.gl20
        KtxAsync.initiate()
        VisUI.load()

        gameDataPath = Files.createTempDirectory("kgdfw-dialog-manager")
        Injector.overrideContext(Context())
        Injector.bindSingleton(Gdx.graphics)
        Injector.bindSingleton(SkinLoader(AssetStorage(asyncContext = Dispatchers.Unconfined)))
        Injector.bindSingleton(PlayerSettingsConfig(FixedSettingsStore(GameConfig("DialogManagerTest", gameDataPath = gameDataPath))))

        scheduler = TestCoroutineScheduler()
        bus = EventBus(TestAsyncFactory(scheduler))
        bus.loop()
        stage = BasicStage(1280f, 720f, FitViewport(1280f, 720f))
        DialogManager(bus).currentStage = stage
        built = BuiltDialogs()
    }

    afterTest {
        VisUI.dispose()
        Injector.restoreContext()
        gameDataPath.toFile().deleteRecursively()
        Gdx.files = null
        Gdx.app = null
        Gdx.graphics = null
        Gdx.gl20 = null
        Gdx.gl = null
    }

    fun handleRequests() = scheduler.advanceUntilIdle()

    test("two requests for one dialog, both sent before either is handled, build and show it once") {
        bus.enqueueShowDialog<PrimaryDialogController>(built)
        bus.enqueueShowDialog<PrimaryDialogController>(built)
        handleRequests()

        built.dialogs shouldHaveSize 1
        stage.activeDialogs shouldContainExactly built.dialogs
    }

    test("a dialog that was hidden is shown when it is asked for again") {
        bus.enqueueShowDialog<PrimaryDialogController>(built)
        handleRequests()
        stage.activeDialogs.single().hide()

        bus.enqueueShowDialog<PrimaryDialogController>(built)
        handleRequests()

        built.dialogs shouldHaveSize 2
        stage.activeDialogs shouldContainExactly listOf(built.dialogs.last())
    }

    test("a dialog whose window closed itself is disposed, and only a new one is open when it is asked for again") {
        bus.enqueueShowDialog<PrimaryDialogController>(built)
        handleRequests()
        val closed = built.dialogs.single()
        closed.view.closeOnEscape()
        stage.keyDown(Input.Keys.ESCAPE)
        closed.isDisposed shouldBe true

        bus.enqueueShowDialog<PrimaryDialogController>(built)
        handleRequests()

        built.dialogs shouldHaveSize 2
        stage.activeDialogs shouldContainExactly listOf(built.dialogs.last())
    }

    test("a dialog whose first show threw is shown when it is asked for again") {
        bus.enqueueShowDialog<FirstShowThrowsDialogController>(built)
        handleRequests()
        built.dialogs.single().isShown shouldBe false

        bus.enqueueShowDialog<FirstShowThrowsDialogController>(built)
        handleRequests()

        built.dialogs shouldHaveSize 2
        built.dialogs.last().isShown shouldBe true
    }

    test("an open dialog does not keep one of a related class from being shown") {
        bus.enqueueShowDialog<SubclassedDialogController>(built)
        bus.enqueueShowDialog<PrimaryDialogController>(built)
        handleRequests()

        built.dialogs shouldHaveSize 2
        stage.activeDialogs shouldContainExactly built.dialogs
    }
})
