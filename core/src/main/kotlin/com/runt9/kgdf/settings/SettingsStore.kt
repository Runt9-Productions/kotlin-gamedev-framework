package com.runt9.kgdf.settings

import com.badlogic.gdx.utils.GdxRuntimeException
import com.runt9.kgdf.game.GameConfig
import com.runt9.kgdf.log.kgdfLogger
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

private const val MOVE_ATTEMPTS = 5
private const val MOVE_RETRY_MILLIS = 50L

/**
 * @param recoverySettings used and saved in place of a file that cannot be read. What the player had chosen is unknown
 * then, so anything they may have opted out of belongs off here.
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

    /** A settings file that cannot be read is renamed, never deleted, and [recoverySettings] take its place. */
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

        settings = try {
            // Windows cannot rename or replace a file that is still open, so an unclosed stream fails the next save.
            Files.newInputStream(settingsFile).use { json.decodeFromStream(serializer, it) }
        } catch (e: Exception) { // A consumer's field serializer can throw any type on a bad value.
            replaceUnreadableFile(e)
            recoverySettings
        }
    }

    private fun replaceUnreadableFile(cause: Exception) {
        val keptFile = unusedKeptFile()
        try {
            // Written before the rename: with no settings file at all, the next start would use defaultSettings.
            val newFile = writeNewFile(recoverySettings, settingsFile)
            moveAtomically(settingsFile, keptFile)
            moveAtomically(newFile, settingsFile)
        } catch (e: Exception) {
            cause.addSuppressed(e)
        }

        val outcome = if (Files.exists(keptFile)) {
            "The file was kept as $keptFile."
        } else {
            "The file could not be replaced now, so the next save replaces it."
        }
        // ERROR because the player's log level is in the file that failed: until it is read, nothing milder is logged.
        logger.error(cause) { "Could not read $settingsFile, using the recovery settings. $outcome" }
    }

    private fun unusedKeptFile() = generateSequence(1) { it + 1 }
        .map { settingsDir.resolve("$USER_SETTINGS_FILE.unreadable-$it") }
        .first { !Files.exists(it) }

    /**
     * Replaces the settings file whole, so a crash at any point leaves either the old file or the new one.
     *
     * @throws GdxRuntimeException if the file could not be replaced. The old file and the current settings are kept.
     */
    fun save(settings: T) {
        try {
            settingsDir.toFile().mkdirs()
            val target = settingsFileBehindLink()
            val newFile = writeNewFile(settings, target)
            moveAtomically(newFile, target)
        } catch (e: IOException) {
            throw GdxRuntimeException("Error writing file: $settingsFile", e)
        }

        this.settings = settings
    }

    /** Writes beside [target], because a move is only atomic within one file system. */
    private fun writeNewFile(settings: T, target: Path): Path {
        val content = json.encodeToString(serializer, settings).encodeToByteArray()
        val newFile = target.resolveSibling("$USER_SETTINGS_FILE.tmp")
        FileOutputStream(newFile.toFile()).use {
            it.write(content)
            // Without this, a power loss after the move can leave the new name on a file whose content never reached the disk.
            it.channel.force(true)
        }
        return newFile
    }

    /** Moving onto a symbolic link would replace the link and leave the file it points at out of date. */
    private fun settingsFileBehindLink(): Path {
        if (!Files.isSymbolicLink(settingsFile)) return settingsFile
        if (!Files.exists(settingsFile)) return settingsFile

        return settingsFile.toRealPath()
    }

    /** Retries, because Windows refuses to move a file that a virus scanner has open, and scanners open each new file. */
    private fun moveAtomically(source: Path, target: Path) {
        repeat(MOVE_ATTEMPTS - 1) {
            try {
                Files.move(source, target, ATOMIC_MOVE)
                return
            } catch (_: FileSystemException) {
                Thread.sleep(MOVE_RETRY_MILLIS)
            }
        }

        Files.move(source, target, ATOMIC_MOVE)
    }
}
