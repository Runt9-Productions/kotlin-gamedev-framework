package com.runt9.kgdf.settings

import com.badlogic.gdx.utils.GdxRuntimeException
import com.runt9.kgdf.game.GameConfig
import com.runt9.kgdf.log.kgdfLogger
import com.runt9.kgdf.util.replaceFile
import com.runt9.kgdf.util.replaceUndecodableFile
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.IOException
import java.nio.file.Files

/**
 * @param recoverySettings used when there is, or may be, a settings file that cannot be read or decoded. What the player
 * had chosen is unknown then, so anything they may have opted out of belongs off here.
 */
abstract class SettingsStore<T : PlayerSettings>(
    gameConfig: GameConfig,
    private val serializer: KSerializer<T>,
    private val defaultSettings: T,
    private val recoverySettings: T = defaultSettings
) {
    private val logger = kgdfLogger()
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }
    private val settingsFile = gameConfig.gameDataPath.resolve(USER_SETTINGS_FILE)

    private lateinit var settings: T

    /**
     * The first call reads the settings file, or writes one with the default settings if there is none.
     *
     * A file that does not decode is copied beside itself, then [recoverySettings] are saved over it if they can be. One
     * that cannot be read or copied is left alone, and the next [save] overwrites it. One that cannot be looked for, as in a
     * folder without search permission, counts as one that cannot be read.
     */
    fun get(): T {
        if (!::settings.isInitialized) {
            load()
        }

        return settings
    }

    private fun load() {
        // `!Files.exists` is also true for a file that cannot be looked for, and would start that player on the defaults.
        if (Files.notExists(settingsFile)) {
            save(defaultSettings)
            return
        }

        // Both failures are logged at ERROR: until the player's own level has been read, nothing milder is logged.
        val content = try {
            Files.readAllBytes(settingsFile)
        } catch (e: IOException) {
            settings = recoverySettings
            logger.error(e) { "Could not read $settingsFile, using the recovery settings. The next save overwrites the file." }
            return
        }

        try {
            settings = json.decodeFromStream(serializer, content.inputStream())
        } catch (e: Exception) { // A consumer's field serializer can throw any type on a bad value.
            settings = recoverySettings
            val outcome = replaceUndecodableFile(
                settingsFile,
                content,
                cause = e,
                whenReplaced = "overwritten with the recovery settings",
                whenNotReplaced = "the recovery settings could not be saved"
            ) { write(encode(recoverySettings)) }
            logger.error(e) { "Could not decode $settingsFile, using the recovery settings. $outcome" }
        }
    }

    /**
     * A crash during a save leaves the old file or the new one whole, except where the file has to be written in place:
     * when it is a symbolic link, or when a new file could not be opened beside it or moved over it. A crash or an error can
     * then leave part of a file.
     *
     * A file that could not be written is logged and does not throw. [get] returns the new [settings] either way, but the
     * next start does not see them unless a later save succeeds.
     *
     * Settings that cannot be encoded, such as a NaN, do throw, and [get] goes on returning the ones from before.
     */
    fun save(settings: T) {
        // Encoded before they become the current settings, or every later save of a copy of them would throw too.
        val content = encode(settings)
        this.settings = settings
        try {
            write(content)
        } catch (e: GdxRuntimeException) {
            logger.error(e) { "Could not save $settingsFile. The new settings last until the game closes, unless a later save succeeds." }
        }
    }

    private fun encode(settings: T) = json.encodeToString(serializer, settings).encodeToByteArray()

    /** @throws GdxRuntimeException if the file could not be written. */
    private fun write(content: ByteArray) {
        replaceFile(settingsFile, content, forceToDisk = true, logger)
    }
}
