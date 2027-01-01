package com.runt9.kgdf.ui.view

import com.badlogic.gdx.scenes.scene2d.Stage
import com.badlogic.gdx.utils.Disposable
import com.runt9.kgdf.ui.Updatable
import com.runt9.kgdf.ui.controller.Controller
import com.runt9.kgdf.ui.viewModel.ViewModel

interface View : Disposable, Updatable {
    val controller: Controller
    val vm: ViewModel

    fun init()
    override fun update() = Unit
    fun remove(): Boolean
    fun getStage(): Stage?

    override fun dispose() {
        if (getStage() != null) {
            remove()
        }
    }

    /**
     * Disposes the controller when the view leaves its stage, however it leaves.
     *
     * Call it only for a real change. libGDX also sets a null stage on an actor that has none, as when a view kept from
     * an earlier build is moved out of its old parent, and disposing then undoes the [Controller.load] of the new build.
     *
     * Not every view is disposed this way. One that never reaches a stage is left to whoever loaded its controller, and a
     * [DialogView] does not call this: [com.runt9.kgdf.ui.controller.DialogController.hide] disposes a dialog.
     */
    fun stageChanged(stage: Stage?) {
        if (stage == null) {
            controller.dispose()
        }
    }
}
