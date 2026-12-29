@file:OptIn(InternalSerializationApi::class)

package com.runt9.kgdf.service

import com.badlogic.gdx.Files
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3FileHandle
import com.runt9.kgdf.game.GameConfig
import com.runt9.kgdf.log.kgdfLogger
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import kotlin.reflect.KClass

const val SAVES_DIR = "saves"
const val SAVED_RUN_FILE = "savedRun"

class InvalidSaveFileException(e: Exception) : Exception(e)

// TODO: Take manifest style from AutoHack and make that another version of this
abstract class SingleFileSaveStateService<T : Any>(
    private val stateType: KClass<T>,
    gameConfig: GameConfig,
    // Default to saved run for roguelikes
    private val filename: String = SAVED_RUN_FILE
) {
    private val logger = kgdfLogger()
    private val cbor = Cbor {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val json = Json {
        prettyPrint = true
        allowStructuredMapKeys = true
    }
    private val savesDir by lazy { gameConfig.gameDataPath.resolve(SAVES_DIR) }

    private fun stateFileHandle() = Lwjgl3FileHandle(savesDir.resolve(filename).toFile(), Files.FileType.Absolute)

    /**
     * An override may skip the write by not calling super. [GameStateService] has already cached the state by then, and
     * [GameStateService.save] has sent its update event, so only the file is left behind. Saving an equal
     * state again does not retry the write unless it is forced.
     */
    open fun saveState(saveState: T) {
        logger.debug { "Saving save state" }
        val saveFile = stateFileHandle()
        saveFile.writeBytes(cbor.encodeToByteArray(stateType.serializer(), saveState), false)
//        saveFile.writeString(json.encodeToString(stateType.serializer(), saveState), false)
    }

    fun loadState(): T {
        logger.debug { "Loading save state" }
        val saveFile = stateFileHandle()
        return cbor.decodeFromByteArray(stateType.serializer(), saveFile.readBytes())
//        return json.decodeFromStream(stateType.serializer(), saveFile.read())
    }

    fun hasSavedFile(): Boolean {
        val fileHandle = stateFileHandle()
        val isRealFile = fileHandle.exists() && fileHandle.readString().isNotEmpty()
        if (!isRealFile) return false

        try {
            loadState()
        } catch (e: Exception) {
            throw InvalidSaveFileException(e)
        }

        return true
    }
    fun clearSavedFile(): Boolean {
        logger.debug { "Clearing saved file" }
        // TODO: Hacky workaround for file not getting deleted sometimes
        stateFileHandle().writeString("", false)
        return stateFileHandle().delete()
    }
}
