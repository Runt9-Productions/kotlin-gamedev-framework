package com.runt9.kgdf.ui.view

import com.badlogic.gdx.Application
import com.badlogic.gdx.Files
import com.badlogic.gdx.Gdx
import com.badlogic.gdx.Graphics
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.graphics.g2d.Batch
import com.badlogic.gdx.scenes.scene2d.Actor
import com.badlogic.gdx.scenes.scene2d.Group
import com.badlogic.gdx.scenes.scene2d.Stage
import com.badlogic.gdx.scenes.scene2d.ui.Skin
import com.badlogic.gdx.utils.viewport.FitViewport
import com.kotcrab.vis.ui.VisUI
import com.runt9.kgdf.testsupport.stub
import com.runt9.kgdf.ui.controller.Controller
import com.runt9.kgdf.ui.viewModel.emptyViewModel
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

private class LoadTrackingController(buildView: (Controller) -> View) : Controller {
    override val vm = emptyViewModel()
    override val view by lazy { buildView(this) }
    val actor get() = view as Actor
    var isLoaded = false
        private set

    override fun load() {
        isLoaded = true
    }

    override fun dispose() {
        super.dispose()
        isLoaded = false
    }
}

private class EmptyGroupView(override val controller: Controller) : GroupView() {
    override val vm = controller.vm
    override fun init() = Unit
}

private class EmptyTableView(override val controller: Controller) : TableView() {
    override val vm = controller.vm
    override fun init() = Unit
}

class ViewDisposalTest : FunSpec({
    lateinit var stage: Stage

    beforeTest {
        Gdx.app = stub<Application>()
        // libGDX's table cells recurse without end while this is null.
        Gdx.files = stub<Files>()
        Gdx.graphics = stub<Graphics>()
        Gdx.gl = stub<GL20>()
        VisUI.load(Skin())
        stage = Stage(FitViewport(1280f, 720f), stub<Batch>())
    }

    afterTest {
        VisUI.dispose()
        Gdx.app = null
        Gdx.files = null
        Gdx.graphics = null
        Gdx.gl = null
    }

    fun parentOnStage() = Group().also(stage::addActor)

    val viewKinds = mapOf<String, (Controller) -> View>(
        "a group view" to ::EmptyGroupView,
        "a table view" to ::EmptyTableView
    )

    val waysToLeave = mapOf<String, (View) -> Unit>(
        "by being removed" to { it.remove() },
        "with the parent it is in" to { (it as Actor).parent.remove() },
        "with everything else on the stage" to { stage.clear() }
    )

    viewKinds.forEach { (kind, buildView) ->
        waysToLeave.forEach { (way, leaveStage) ->
            test("$kind is disposed when it leaves its stage $way") {
                val controller = LoadTrackingController(buildView)
                controller.load()
                parentOnStage().addActor(controller.actor)

                leaveStage(controller.view)

                controller.isLoaded shouldBe false
            }
        }

        test("$kind kept from a cleared stage stays loaded when it is loaded again and added to a new parent") {
            val controller = LoadTrackingController(buildView)
            controller.load()
            parentOnStage().addActor(controller.actor)
            stage.clear()

            controller.load()
            parentOnStage().addActor(controller.actor)

            controller.isLoaded shouldBe true
        }
    }
})
