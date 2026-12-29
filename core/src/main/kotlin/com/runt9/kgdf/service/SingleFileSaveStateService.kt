@file:OptIn(InternalSerializationApi::class)

package com.runt9.kgdf.service

import com.badlogic.gdx.Files
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3FileHandle
import com.runt9.kgdf.game.GameConfig
import com.runt9.kgdf.log.kgdfLogger
import com.runt9.kgdf.util.replaceFile
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import kotlin.reflect.KClass

const val SAVES_DIR = "saves"
const val SAVED_RUN_FILE = "savedRun"

/**
 * True makes every save wait until it is on the disk, on the thread that saves. Only a power loss or a crash of the operating
 * system needs that: a crash of the game leaves a whole save either way.
 */
private const val FORCE_SAVES_TO_DISK = false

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

    // Everything that opens the file is synchronized. A save still being written could otherwise move its file into place after
    // a clear, and Windows can refuse to replace a file that is being read.
    private fun stateFileHandle() = Lwjgl3FileHandle(savesDir.resolve(filename).toFile(), Files.FileType.Absolute)

    /**
     * An override may skip the write by not calling super. [GameStateService] has already cached the state by then, and
     * [GameStateService.save] has sent its update event, so only the file is left behind. Saving an equal
     * state again does not retry the write unless it is forced.
     *
     * A crash of the game during the write leaves the old save or the new one whole, unless the save file is a symbolic
     * link or could not be replaced, which logs a WARN. It is then written in place, and a crash can leave part of it.
     */
    @Synchronized
    open fun saveState(saveState: T) {
        logger.debug { "Saving save state" }
        val content = cbor.encodeToByteArray(stateType.serializer(), saveState)
//        val content = json.encodeToString(stateType.serializer(), saveState).encodeToByteArray()
        replaceFile(savesDir.resolve(filename), content, FORCE_SAVES_TO_DISK, logger)
    }

    @Synchronized
    fun loadState(): T {
        logger.debug { "Loading save state" }
        val saveFile = stateFileHandle()
        return cbor.decodeFromByteArray(stateType.serializer(), saveFile.readBytes())
//        return json.decodeFromStream(stateType.serializer(), saveFile.read())
    }

    @Synchronized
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

    @Synchronized
    fun clearSavedFile(): Boolean {
        logger.debug { "Clearing saved file" }
        // TODO: Hacky workaround for file not getting deleted sometimes
        stateFileHandle().writeString("", false)
        return stateFileHandle().delete()
    }
}
