package com.runt9.kgdf.settings

import com.badlogic.gdx.utils.GdxRuntimeException
import com.runt9.kgdf.game.GameConfig
import com.runt9.kgdf.log.kgdfLogger
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE

/**
 * @param recoverySettings used when there is a settings file that cannot be read or decoded. What the player had chosen
 * is unknown then, so anything they may have opted out of belongs off here.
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
    private val settingsDir = gameConfig.gameDataPath
    private val settingsFile = settingsDir.resolve(USER_SETTINGS_FILE)

    private lateinit var settings: T

    /**
     * The first call reads the settings file, or writes one with the default settings if there is none.
     *
     * A file that does not decode is copied beside itself, then [recoverySettings] are saved over it if they can be. One
     * that cannot be read or copied is left alone, and the next [save] overwrites it.
     *
     * @throws GdxRuntimeException if there is no settings file and one could not be written.
     */
    fun get(): T {
        if (!::settings.isInitialized) {
            load()
        }

        return settings
    }

    private fun load() {
        if (!Files.exists(settingsFile)) {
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
            val outcome = replaceUndecodableFile(content, e)
            logger.error(e) { "Could not decode $settingsFile, using the recovery settings. $outcome" }
        }
    }

    /** Never throws. A failure is added to [cause], and the returned sentence says how far this got. */
    private fun replaceUndecodableFile(content: ByteArray, cause: Exception): String {
        var outcome = "The file could not be copied, so the next save overwrites it."
        try {
            val copy = unusedCopyFile()
            writeToDisk(copy, content)
            outcome = "The file was copied to $copy, but the recovery settings could not be saved."
            save(recoverySettings)
            outcome = "The file was copied to $copy and overwritten with the recovery settings."
        } catch (e: Exception) {
            cause.addSuppressed(e)
        }

        return outcome
    }

    private fun unusedCopyFile() = generateSequence(1) { it + 1 }
        .map { settingsDir.resolve("$USER_SETTINGS_FILE.unreadable-$it") }
        .first { !Files.exists(it) }

    /**
     * A crash during a save leaves the old file or the new one whole, except where the file has to be written in place:
     * when it is a symbolic link, or when a new file could not be opened beside it or moved over it. A crash or an error can
     * then leave part of a file.
     *
     * @throws GdxRuntimeException if the file could not be written. [get] still returns the previous settings.
     */
    fun save(settings: T) {
        val content = json.encodeToString(serializer, settings).encodeToByteArray()
        settingsDir.toFile().mkdirs()
        try {
            write(content)
        } catch (e: IOException) {
            throw GdxRuntimeException("Error writing file: $settingsFile", e)
        }

        this.settings = settings
    }

    private fun write(content: ByteArray) {
        // Replacing a link would leave the file it points at out of date.
        if (Files.isSymbolicLink(settingsFile)) {
            Files.write(settingsFile, content)
            return
        }

        try {
            replaceAtomically(content)
        } catch (e: FileSystemException) {
            // Only a refused open or move is this type. A full disk fails the write with a plain IOException, and writing in
            // place then would empty the old file with no room for the new content.
            logger.warn(e) { "Could not replace $settingsFile, writing it in place" }
            Files.write(settingsFile, content)
        }
    }

    private fun replaceAtomically(content: ByteArray) {
        val newFile = settingsDir.resolve("$USER_SETTINGS_FILE.tmp")
        writeToDisk(newFile, content)
        Files.move(newFile, settingsFile, ATOMIC_MOVE)
    }

    /** Returns once [content] is on the disk, so that a power loss cannot undo it after the old file has been replaced. */
    private fun writeToDisk(file: Path, content: ByteArray) {
        FileChannel.open(file, CREATE, WRITE, TRUNCATE_EXISTING).use {
            val remaining = ByteBuffer.wrap(content)
            while (remaining.hasRemaining()) {
                it.write(remaining)
            }
            it.force(true)
        }
    }
}
