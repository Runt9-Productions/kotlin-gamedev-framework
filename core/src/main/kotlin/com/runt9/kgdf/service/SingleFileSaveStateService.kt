@file:OptIn(InternalSerializationApi::class)

package com.runt9.kgdf.service

import com.badlogic.gdx.Files
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3FileHandle
import com.badlogic.gdx.utils.GdxRuntimeException
import com.runt9.kgdf.game.GameConfig
import com.runt9.kgdf.log.kgdfLogger
import com.runt9.kgdf.util.replaceFile
import com.runt9.kgdf.util.replaceUndecodableFile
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
/**
 * @param setAsideUndecodableSave true makes [hasSavedFile] treat a save that does not decode as no save instead of throwing,
 * so [GameStateService.load] starts a new state. The file is first copied to `<filename>.unreadable-<n>` beside it, then
 * cleared. If the copy fails, the file is left alone and the next save overwrites it, which in [GameStateService.load] is
 * the save of the new state. On a disk that takes no writes that save fails too, so [GameStateService.load] throws, as on a
 * first start, and the file stays.
 * Only an ERROR line says that a save was set aside.
 */
abstract class SingleFileSaveStateService<T : Any>(
    private val stateType: KClass<T>,
    gameConfig: GameConfig,
    // Default to saved run for roguelikes
    private val filename: String = SAVED_RUN_FILE,
    private val setAsideUndecodableSave: Boolean = false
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
        return decode(stateFileHandle().readBytes())
    }

    private fun decode(content: ByteArray): T {
        return cbor.decodeFromByteArray(stateType.serializer(), content)
//        return json.decodeFromString(stateType.serializer(), content.decodeToString())
    }

    /**
     * @throws InvalidSaveFileException if the save does not decode, unless the service sets such a save aside.
     * @throws GdxRuntimeException if the file could not be read. That may pass, so the save is never set aside for it.
     */
    @Synchronized
    fun hasSavedFile(): Boolean {
        val fileHandle = stateFileHandle()
        if (!fileHandle.exists()) return false

        val content = fileHandle.readBytes()
        if (content.isEmpty()) return false

        try {
            decode(content)
        } catch (e: Exception) {
            if (!setAsideUndecodableSave) throw InvalidSaveFileException(e)

            setAside(content, e)
            return false
        }

        return true
    }

    private fun setAside(content: ByteArray, cause: Exception) {
        val saveFile = savesDir.resolve(filename)
        val outcome = replaceUndecodableFile(
            saveFile,
            content,
            cause,
            whenReplaced = "cleared",
            whenNotReplaced = "could not be cleared, so the next save overwrites it"
        ) { clearSavedFile() }
        logger.error(cause) { "Could not decode $saveFile, treating it as no save. $outcome" }
    }

    @Synchronized
    fun clearSavedFile(): Boolean {
        logger.debug { "Clearing saved file" }
        // TODO: Hacky workaround for file not getting deleted sometimes
        stateFileHandle().writeString("", false)
        return stateFileHandle().delete()
    }
}
