package com.runt9.kgdf.service

import com.badlogic.gdx.utils.GdxRuntimeException
import com.runt9.kgdf.game.GameConfig
import com.runt9.kgdf.log.KgdfLog
import com.runt9.kgdf.log.LogLevel
import com.runt9.kgdf.log.LogSink
import com.runt9.kgdf.testsupport.capturingLogs
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.Serializable
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.createLinkPointingTo
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.reflect.KClass

// Not the default name, so a copy named after the default one shows.
private const val NAMED_SAVE_FILE = "namedSave"
private const val COPY_FILE = "namedSave.unreadable-1"

@Serializable
private class LevelAndLivesState(val level: Int = 1, val lives: Int = 3)

/** [LevelAndLivesState] as another version of a game has it: one property fewer, and another default for the shared one. */
@Serializable
private class LivesState(val lives: Int = 5)

/** Refuses a [LevelAndLivesState] save of level 0, with an [IllegalStateException] rather than a serialization exception. */
@Serializable
private class PositiveLevelState(val level: Int = 1) {
    init {
        check(level > 0) { "Level must be positive" }
    }
}

private class VersionedSaveStateService<T : Any>(stateType: KClass<T>, gameConfig: GameConfig) :
    SingleFileSaveStateService<T>(stateType, gameConfig)

private class SettingAsideSaveStateService<T : Any>(stateType: KClass<T>, gameConfig: GameConfig, filename: String = NAMED_SAVE_FILE) :
    SingleFileSaveStateService<T>(stateType, gameConfig, filename, setAsideUndecodableSave = true)

class SingleFileSaveStateServiceTest : FunSpec({
    lateinit var gameConfig: GameConfig
    lateinit var savesDir: Path
    lateinit var saveFile: Path
    lateinit var service: CounterSaveStateService
    lateinit var namedSaveFile: Path
    lateinit var settingAsideService: SingleFileSaveStateService<CounterState>

    beforeTest {
        val gameDataPath = tempdir().toPath()
        savesDir = gameDataPath.resolve("saves").createDirectory()
        saveFile = savesDir.resolve("savedRun")
        gameConfig = GameConfig("SingleFileSaveStateServiceTest", gameDataPath = gameDataPath)
        service = CounterSaveStateService(gameConfig)
        namedSaveFile = savesDir.resolve(NAMED_SAVE_FILE)
        settingAsideService = SettingAsideSaveStateService(CounterState::class, gameConfig)
    }

    // A crash cannot be staged, so this looks for its cause: a second name for the old save shows any write into it.
    test("saving never writes into the existing save") {
        service.saveState(CounterState(count = 1))
        val firstSave = saveFile.readBytes()
        val oldSave = savesDir.resolve("old").createLinkPointingTo(saveFile)

        service.saveState(CounterState(count = 2))

        oldSave.readBytes() shouldBe firstSave
        service.loadState().count shouldBe 2
    }

    test("a temporary file left by a crash is not a save, and the next save overwrites it") {
        service.saveState(CounterState(count = 1))
        val expectedSave = saveFile.readBytes()
        // Longer than the next save, so whatever of it is not overwritten shows.
        service.saveState(CounterState(count = Int.MAX_VALUE))
        service.hasSavedFile() shouldBe true
        saveFile.moveTo(savesDir.resolve("savedRun.tmp"))

        service.hasSavedFile() shouldBe false

        service.saveState(CounterState(count = 1))
        saveFile.readBytes() shouldBe expectedSave
        // Still there under its own name if saving used a different temporary file.
        savesDir.listDirectoryEntries().map { it.name } shouldBe listOf("savedRun")
    }

    test("an empty file, which a failed delete leaves, is not a save") {
        service.saveState(CounterState(count = 1))
        service.hasSavedFile() shouldBe true

        saveFile.writeBytes(ByteArray(0))

        service.hasSavedFile() shouldBe false
    }

    test("a save that does not decode is reported, not taken for a missing one") {
        service.saveState(CounterState(count = 1))
        val content = saveFile.readBytes()
        saveFile.writeBytes(content.copyOf(content.size / 2))

        shouldThrow<InvalidSaveFileException> { service.hasSavedFile() }
    }

    context("a service that sets aside a save it cannot decode") {
        test("copies the save once and then reports no save") {
            // Control: a save that decodes is kept.
            settingAsideService.saveState(CounterState(count = 1))
            settingAsideService.hasSavedFile() shouldBe true
            val damagedSave = "not a save".encodeToByteArray()
            namedSaveFile.writeBytes(damagedSave)

            capturingLogs(LogLevel.ERROR) { logs ->
                settingAsideService.hasSavedFile() shouldBe false
                settingAsideService.hasSavedFile() shouldBe false

                logs.entries.single().message shouldContain COPY_FILE
            }
            savesDir.listDirectoryEntries().map { it.name } shouldBe listOf(COPY_FILE)
            savesDir.resolve(COPY_FILE).readBytes() shouldBe damagedSave
        }

        test("sets aside a save that fails with an exception of the state's own") {
            VersionedSaveStateService(LevelAndLivesState::class, gameConfig).saveState(LevelAndLivesState(level = 0))
            val positiveLevelService = SettingAsideSaveStateService(PositiveLevelState::class, gameConfig, SAVED_RUN_FILE)

            capturingLogs(LogLevel.ERROR) { positiveLevelService.hasSavedFile() shouldBe false }

            savesDir.listDirectoryEntries().map { it.name } shouldBe listOf("savedRun.unreadable-1")
        }

        test("reports no save, leaves the file alone and logs both failures when it cannot be copied") {
            val damagedSave = "not a save".encodeToByteArray()
            namedSaveFile.writeBytes(damagedSave)
            // A name that looks free and cannot be written: the link points into a directory that does not exist.
            savesDir.resolve(COPY_FILE).createSymbolicLinkPointingTo(savesDir.resolve("missing").resolve("file"))

            capturingLogs(LogLevel.ERROR) { logs ->
                settingAsideService.hasSavedFile() shouldBe false

                val entry = logs.entries.single()
                entry.message shouldContain "could not be copied"
                // The logged exception is why the save did not decode, and carries why it could not be copied.
                entry.throwable.shouldNotBeNull().suppressed.toList() shouldHaveSize 1
            }
            namedSaveFile.readBytes() shouldBe damagedSave
        }

        // A directory cannot be read as a file by any user, on any platform.
        test("throws for a save whose bytes cannot be read, and leaves it alone") {
            namedSaveFile.createDirectory()

            shouldThrow<GdxRuntimeException> { settingAsideService.hasSavedFile() }

            savesDir.listDirectoryEntries().map { it.name } shouldBe listOf(NAMED_SAVE_FILE)
        }
    }

    test("a save holding a property the state no longer has still loads") {
        VersionedSaveStateService(LevelAndLivesState::class, gameConfig).saveState(LevelAndLivesState(lives = 2))

        VersionedSaveStateService(LivesState::class, gameConfig).loadState().lives shouldBe 2
    }

    test("a value saved while it was the default stays the same when a later version changes the default") {
        VersionedSaveStateService(LivesState::class, gameConfig).saveState(LivesState())

        VersionedSaveStateService(LevelAndLivesState::class, gameConfig).loadState().lives shouldBe 5
    }

    // Overlapping calls would need real threads. Each call logs from inside itself, so the sink looks for the lock there.
    test("saving, loading, clearing and setting aside all hold the service's lock, so they cannot overlap") {
        val lockHeld = mutableListOf<Boolean>()

        // For its restoring of the sink and the level; the sink it installs is replaced.
        capturingLogs {
            KgdfLog.sink = LogSink { _, _, _ -> lockHeld += Thread.holdsLock(settingAsideService) }
            settingAsideService.saveState(CounterState(count = 1))
            settingAsideService.loadState()
            settingAsideService.clearSavedFile()

            namedSaveFile.writeBytes("not a save".encodeToByteArray())
            // Two lines: the clear inside it, which takes the lock itself, and the ERROR.
            settingAsideService.hasSavedFile()
        }

        lockHeld shouldBe listOf(true, true, true, true, true)
    }

    test("clearing empties the save before deleting it, so a delete that fails still clears it") {
        service.saveState(CounterState(count = 1))
        // Still shows the content once the save's own name is gone.
        val secondName = savesDir.resolve("second").createLinkPointingTo(saveFile)

        service.clearSavedFile() shouldBe true

        saveFile.exists() shouldBe false
        secondName.readBytes().size shouldBe 0
    }
})
