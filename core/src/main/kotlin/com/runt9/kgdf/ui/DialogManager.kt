package com.runt9.kgdf.ui

import com.badlogic.gdx.utils.Disposable
import com.runt9.kgdf.event.ShowDialogRequest
import com.runt9.kgdf.ext.dynamicInject
import com.runt9.kgdf.ext.dynamicInjectCheckAssignableFrom
import com.runt9.kgdf.event.EventBus
import com.runt9.kgdf.event.HandlesEvent
import com.runt9.kgdf.ui.controller.DialogController
import com.runt9.kgdf.ui.core.BasicStage
import ktx.async.onRenderingThread
import kotlin.reflect.KClass

class DialogManager(private val eventBus: EventBus) : Disposable {
    var currentStage: BasicStage? = null

    init {
        eventBus.registerHandlers(this)
    }

    @HandlesEvent
    suspend fun showDialog(event: ShowDialogRequest<*>) = onRenderingThread {
        currentStage?.run {
            if (isDialogOpen(event.dialogClass)) return@run

            val injects = event.data.map { dynamicInjectCheckAssignableFrom(it::class.java) to it }.toTypedArray()
            val dialog = dynamicInject(event.dialogClass, *injects)
            dialog.show(this)
        }
    }

    /**
     * Asks the view, because a dialog whose window closes itself, as a close button does, stays in
     * [BasicStage.activeDialogs] with [DialogController.isShown] still true.
     */
    private fun BasicStage.isDialogOpen(dialogClass: KClass<out DialogController>) =
        activeDialogs.any { it::class == dialogClass && it.view.stage != null }

    override fun dispose() {
        eventBus.unregisterHandlers(this)
    }
}
