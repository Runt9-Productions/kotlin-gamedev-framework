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
     * A show that threw half way leaves its view on the stage without [DialogController.isShown], and a view removed
     * without its controller leaves [DialogController.isShown] true.
     */
    private fun BasicStage.isDialogOpen(dialogClass: KClass<out DialogController>) = activeDialogs
        .filter { it::class == dialogClass }
        .any { it.isShown && it.view.stage != null }

    override fun dispose() {
        eventBus.unregisterHandlers(this)
    }
}
