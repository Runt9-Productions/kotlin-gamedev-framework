package com.runt9.kgdf.settings

import com.runt9.kgdf.game.GameConfig
import com.runt9.kgdf.log.LogLevel
import com.runt9.kgdf.testsupport.capturingLogs
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.createLinkPointingTo
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

private const val COPY_FILE = "settings.json.unreadable-1"
private const val NEW_FILE = "settings.json.tmp"

/** Throws [StringIndexOutOfBoundsException], not a serialization exception, on an empty value. */
private object InitialSerializer : KSerializer<Char> {
    override val descriptor = PrimitiveSerialDescriptor("Initial", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Char) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder) = decoder.decodeString()[0]
}

@Serializable
private data class TestSettings(
    override val fullscreen: Boolean = false,
    override val vsync: Boolean = true,
    override val minLogLevel: LogLevel = LogLevel.ERROR,
    override val resolution: Resolution = Resolution(1280, 720, 60),
    override val uiScale: Float = 1f,
    override val mainVolume: Float = 1f,
    override val soundVolume: Float = 1f,
    override val musicVolume: Float = 1f,
    override val usageData: Boolean = true,
    @Serializable(InitialSerializer::class) val initial: Char = 'a'
) : PlayerSettings()

private val recoverySettings = TestSettings(usageData = false)

private class TestSettingsStore(dir: Path, recovery: TestSettings = recoverySettings) : SettingsStore<TestSettings>(
    GameConfig("Settings Test", gameDataPath = dir),
    TestSettings.serializer(),
    defaultSettings = TestSettings(),
    recoverySettings = recovery
)

private fun Path.fileNames() = listDirectoryEntries().map { it.name }

class SettingsStoreTest : FunSpec({
    fun newDir() = tempdir().toPath()

    context("a file that does not decode is copied and the recovery settings are used") {
        withData(
            mapOf(
                "cut off half way" to """{ "fullscreen": tr""",
                "a field serializer that throws its own exception type" to """{ "initial": "" }"""
            )
        ) { content ->
            val dir = newDir()
            dir.resolve(USER_SETTINGS_FILE).writeText(content)

            // ERROR is the level in force until the settings have been read.
            capturingLogs(LogLevel.ERROR) { logs ->
                TestSettingsStore(dir).get() shouldBe recoverySettings

                logs.entries shouldHaveSize 1
                logs.entries.single().message shouldContain COPY_FILE
            }
            dir.resolve(COPY_FILE).readText() shouldBe content
        }
    }

    test("the start after a recovery reads the recovery settings from the file, with nothing left to recover") {
        val dir = newDir()
        dir.resolve(USER_SETTINGS_FILE).writeText("not json")
        capturingLogs { TestSettingsStore(dir).get() }

        capturingLogs(LogLevel.ERROR) { logs ->
            TestSettingsStore(dir).get() shouldBe recoverySettings

            logs.entries shouldHaveSize 0
        }
    }

    // A directory cannot be read as a file by any user, on any platform.
    test("a file whose bytes cannot be read is left alone and the recovery settings are used") {
        val dir = newDir()
        dir.resolve(USER_SETTINGS_FILE).createDirectory()

        capturingLogs(LogLevel.ERROR) { logs ->
            TestSettingsStore(dir).get() shouldBe recoverySettings

            logs.entries shouldHaveSize 1
        }
        dir.fileNames() shouldBe listOf(USER_SETTINGS_FILE)
    }

    test("a file that does not decode and cannot be copied is left alone and the recovery settings are used") {
        val dir = newDir()
        dir.resolve(USER_SETTINGS_FILE).writeText("not json")
        // A name that looks free and cannot be written: the link points into a directory that does not exist.
        dir.resolve(COPY_FILE).createSymbolicLinkPointingTo(dir.resolve("missing").resolve("file"))

        capturingLogs(LogLevel.ERROR) { logs ->
            TestSettingsStore(dir).get() shouldBe recoverySettings

            logs.entries.single().message shouldNotContain COPY_FILE
        }
        dir.resolve(USER_SETTINGS_FILE).readText() shouldBe "not json"
    }

    test("the start goes on when the recovery settings cannot be saved") {
        val dir = newDir()
        dir.resolve(USER_SETTINGS_FILE).writeText("not json")
        // JSON has no NaN, so encoding these settings throws.
        val unsavable = TestSettings(uiScale = Float.NaN)

        capturingLogs(LogLevel.ERROR) { logs ->
            TestSettingsStore(dir, recovery = unsavable).get() shouldBe unsavable

            logs.entries.single().message shouldContain "could not be saved"
        }
    }

    test("a second file that does not decode does not replace the first copy") {
        val dir = newDir()
        listOf("first", "second").forEach { content ->
            dir.resolve(USER_SETTINGS_FILE).writeText(content)
            capturingLogs { TestSettingsStore(dir).get() }
        }

        dir.listDirectoryEntries("*unreadable*").map { it.readText() } shouldContainExactlyInAnyOrder listOf("first", "second")
    }

    test("a key the settings no longer have is ignored, and the rest of the file is still read") {
        val dir = newDir()
        dir.resolve(USER_SETTINGS_FILE).writeText("""{ "removedKey": 1, "uiScale": 2.0 }""")

        TestSettingsStore(dir).get() shouldBe TestSettings(uiScale = 2f)
    }

    test("a save that cannot replace the file writes it in place") {
        val dir = newDir()
        dir.resolve(USER_SETTINGS_FILE).writeText("""{ "uiScale": 2.0 }""")
        dir.resolve(NEW_FILE).createDirectory()

        TestSettingsStore(dir).save(TestSettings(uiScale = 3f))

        TestSettingsStore(dir).get().uiScale shouldBe 3f
    }

    // Linux's /dev/full opens as usual and fails every write the way a full disk does.
    val fullDevice = Path.of("/dev/full")
    test("a save whose new file opens but cannot be written leaves the old file alone").config(enabled = fullDevice.exists()) {
        val dir = newDir()
        val file = dir.resolve(USER_SETTINGS_FILE)
        file.writeText("""{ "uiScale": 2.0 }""")
        dir.resolve(NEW_FILE).createSymbolicLinkPointingTo(fullDevice)

        capturingLogs { TestSettingsStore(dir).save(TestSettings(uiScale = 3f)) }

        file.readText() shouldBe """{ "uiScale": 2.0 }"""
    }

    test("recovery settings that do not fit on a full disk are reported as not saved").config(enabled = fullDevice.exists()) {
        val dir = newDir()
        dir.resolve(USER_SETTINGS_FILE).writeText("not json")
        dir.resolve(NEW_FILE).createSymbolicLinkPointingTo(fullDevice)

        capturingLogs(LogLevel.ERROR) { logs ->
            TestSettingsStore(dir).get() shouldBe recoverySettings

            logs.entries.single().message shouldContain "could not be saved"
        }
    }

    test("settings that cannot be written are logged and kept for the session, and the next save writes its own") {
        val dir = newDir()
        // No file can be written over a directory.
        val blocker = dir.resolve(USER_SETTINGS_FILE).createDirectory()
        val store = TestSettingsStore(dir)

        capturingLogs(LogLevel.ERROR) { logs ->
            store.save(TestSettings(uiScale = 3f))

            logs.entries shouldHaveSize 1
        }
        store.get().uiScale shouldBe 3f

        blocker.deleteExisting()
        store.save(store.get().copy(mainVolume = 0.5f))

        TestSettingsStore(dir).get() shouldBe TestSettings(uiScale = 3f, mainVolume = 0.5f)
    }

    test("a first start that cannot write a settings file uses the default settings") {
        val notADirectory = newDir().resolve("file")
        notADirectory.writeText("")

        capturingLogs(LogLevel.ERROR) { logs ->
            TestSettingsStore(notADirectory).get() shouldBe TestSettings()

            logs.entries shouldHaveSize 1
        }
    }

    // A crash cannot be staged, so this looks for its cause: a second name for the old file shows any write into it.
    test("saving never writes into the existing file") {
        val dir = newDir()
        val file = dir.resolve(USER_SETTINGS_FILE)
        file.writeText("""{ "uiScale": 2.0 }""")
        val oldFile = dir.resolve("old").createLinkPointingTo(file)

        TestSettingsStore(dir).save(TestSettings(uiScale = 3f))

        oldFile.readText() shouldBe """{ "uiScale": 2.0 }"""
        TestSettingsStore(dir).get().uiScale shouldBe 3f
    }

    test("saving through a symbolic link keeps the link and updates the file it points at") {
        val dir = newDir()
        val linkedFile = dir.resolve("elsewhere").createDirectory().resolve("linked.json")
        linkedFile.writeText("{}")
        val link = dir.resolve(USER_SETTINGS_FILE).createSymbolicLinkPointingTo(linkedFile)

        TestSettingsStore(dir).save(TestSettings(uiScale = 3f))

        link.isSymbolicLink() shouldBe true
        linkedFile.readText() shouldContain "3.0"
    }

    test("a first start on a symbolic link that points at nothing creates the file it points at") {
        val dir = newDir()
        val linkedFile = dir.resolve("missing.json")
        dir.resolve(USER_SETTINGS_FILE).createSymbolicLinkPointingTo(linkedFile)

        TestSettingsStore(dir).get() shouldBe TestSettings()

        linkedFile.exists() shouldBe true
    }

    test("the first start writes a settings file into a directory that does not exist yet") {
        val dir = newDir().resolve("company").resolve("title")

        TestSettingsStore(dir).get() shouldBe TestSettings()

        dir.resolve(USER_SETTINGS_FILE).exists() shouldBe true
    }

    test("saved settings are indented JSON of the changed values only, read by the next start, with no other file left") {
        val dir = newDir()
        val changed = TestSettings(fullscreen = true, minLogLevel = LogLevel.DEBUG)

        TestSettingsStore(dir).save(changed)

        dir.resolve(USER_SETTINGS_FILE).readText() shouldBe """
            {
                "fullscreen": true,
                "minLogLevel": "DEBUG"
            }
        """.trimIndent()
        TestSettingsStore(dir).get() shouldBe changed
        dir.fileNames() shouldBe listOf(USER_SETTINGS_FILE)
    }
})
