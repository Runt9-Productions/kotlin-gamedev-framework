package com.runt9.kgdf.service

import com.runt9.kgdf.game.GameConfig
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.createLinkPointingTo
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.readBytes

class SingleFileSaveStateServiceTest : FunSpec({
    lateinit var savesDir: Path
    lateinit var saveFile: Path
    lateinit var service: CounterSaveStateService

    beforeTest {
        val gameDataPath = tempdir().toPath()
        savesDir = gameDataPath.resolve("saves").createDirectory()
        saveFile = savesDir.resolve("savedRun")
        service = CounterSaveStateService(GameConfig("SingleFileSaveStateServiceTest", gameDataPath = gameDataPath))
    }

    // A crash cannot be staged, so this looks for its cause: a second name for the old save shows any write into it.
    test("saving never writes into the existing save, and leaves no other file") {
        service.saveState(CounterState(count = 1))
        val firstSave = saveFile.readBytes()
        val oldSave = savesDir.resolve("old").createLinkPointingTo(saveFile)

        service.saveState(CounterState(count = 2))

        oldSave.readBytes() shouldBe firstSave
        service.loadState().count shouldBe 2
        savesDir.listDirectoryEntries().map { it.name } shouldContainExactlyInAnyOrder listOf("savedRun", "old")
    }

    test("a temporary file left by a crash is not a save, before or after clearing, and does not end up in the next one") {
        service.saveState(CounterState(count = 1))
        val expectedSave = saveFile.readBytes()
        // Longer than the next save, so whatever of it is not overwritten shows.
        service.saveState(CounterState(count = Int.MAX_VALUE))
        saveFile.moveTo(savesDir.resolve("savedRun.tmp"))

        service.hasSavedFile() shouldBe false
        service.clearSavedFile()
        service.hasSavedFile() shouldBe false

        service.saveState(CounterState(count = 1))
        saveFile.readBytes() shouldBe expectedSave
    }

    test("an empty file, which a failed delete leaves, is not a save") {
        saveFile.createFile()

        service.hasSavedFile() shouldBe false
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
