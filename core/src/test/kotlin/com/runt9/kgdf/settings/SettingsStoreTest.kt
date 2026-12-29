package com.runt9.kgdf.settings

import com.badlogic.gdx.utils.GdxRuntimeException
import com.runt9.kgdf.game.GameConfig
import com.runt9.kgdf.log.LogLevel
import com.runt9.kgdf.testsupport.capturingLogs
import io.kotest.assertions.throwables.shouldThrow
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
import kotlin.io.path.exists
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

private const val KEPT_FILE = "settings.json.unreadable-1"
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

private class TestSettingsStore(dir: Path) : SettingsStore<TestSettings>(
    GameConfig("Settings Test", gameDataPath = dir),
    TestSettings.serializer(),
    defaultSettings = TestSettings(),
    recoverySettings = recoverySettings
)

private fun Path.fileNames() = listDirectoryEntries().map { it.name }

/** Lets the new file be written but not moved: an existing file in a read-only directory can be written, never renamed. */
private fun <T> withMovesRefused(dir: Path, block: () -> T): T {
    dir.resolve(NEW_FILE).writeText("")
    dir.toFile().setWritable(false)

    return try {
        block()
    } finally {
        dir.toFile().setWritable(true)
    }
}

class SettingsStoreTest : FunSpec({
    fun newDir() = tempdir().toPath()

    context("a file that cannot be read is kept under another name and the recovery settings are used") {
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
                logs.entries.single().message shouldContain KEPT_FILE
            }
            dir.resolve(KEPT_FILE).readText() shouldBe content
        }
    }

    test("the recovery settings are still in use on the start after") {
        val dir = newDir()
        dir.resolve(USER_SETTINGS_FILE).writeText("not json")
        capturingLogs { TestSettingsStore(dir).get() }

        TestSettingsStore(dir).get() shouldBe recoverySettings
    }

    // With the file gone and nothing in its place, the next start would be a first start on the defaults.
    test("an unreadable file stays in place when the recovery settings cannot be written") {
        val dir = newDir()
        dir.resolve(USER_SETTINGS_FILE).writeText("not json")
        dir.resolve(NEW_FILE).createDirectory()

        capturingLogs { TestSettingsStore(dir).get() } shouldBe recoverySettings

        dir.resolve(USER_SETTINGS_FILE).readText() shouldBe "not json"
    }

    test("a second unreadable file does not replace the one already kept") {
        val dir = newDir()
        listOf("first", "second").forEach { content ->
            dir.resolve(USER_SETTINGS_FILE).writeText(content)
            capturingLogs { TestSettingsStore(dir).get() }
        }

        dir.listDirectoryEntries("*unreadable*").map { it.readText() } shouldContainExactlyInAnyOrder listOf("first", "second")
    }

    test("an unreadable file that cannot be renamed stays where it is and the recovery settings are used") {
        val dir = newDir()
        val file = dir.resolve(USER_SETTINGS_FILE)
        file.writeText("not json")

        capturingLogs(LogLevel.ERROR) { logs ->
            withMovesRefused(dir) { TestSettingsStore(dir).get() } shouldBe recoverySettings

            logs.entries shouldHaveSize 1
            logs.entries.single().message shouldNotContain KEPT_FILE
        }
        dir.fileNames() shouldContainExactlyInAnyOrder listOf(USER_SETTINGS_FILE, NEW_FILE)
        file.readText() shouldBe "not json"
    }

    test("a key the settings no longer have is ignored, and the rest of the file is still read") {
        val dir = newDir()
        dir.resolve(USER_SETTINGS_FILE).writeText("""{ "removedKey": 1, "uiScale": 2.0 }""")

        TestSettingsStore(dir).get() shouldBe TestSettings(uiScale = 2f)
    }

    test("a save that fails throws and keeps the old file and the current settings") {
        val dir = newDir()
        val file = dir.resolve(USER_SETTINGS_FILE)
        file.writeText("""{ "uiScale": 2.0 }""")
        val store = TestSettingsStore(dir)
        store.get().uiScale shouldBe 2f

        withMovesRefused(dir) {
            shouldThrow<GdxRuntimeException> { store.save(TestSettings(uiScale = 3f)) }
        }

        store.get().uiScale shouldBe 2f
        file.readText() shouldBe """{ "uiScale": 2.0 }"""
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

    // The directory in the way fails a write beside the link: the linked file may be on another file system, where a
    // move from there is not atomic.
    test("saving through a symbolic link updates the file it points at, from a new file written beside that file") {
        val dir = newDir()
        dir.resolve(NEW_FILE).createDirectory()
        val linkedFile = dir.resolve("elsewhere").createDirectory().resolve("linked.json")
        linkedFile.writeText("{}")
        val link = dir.resolve(USER_SETTINGS_FILE).createSymbolicLinkPointingTo(linkedFile)

        TestSettingsStore(dir).save(TestSettings(uiScale = 3f))

        link.isSymbolicLink() shouldBe true
        linkedFile.readText() shouldContain "3.0"
    }

    test("a first start on a symbolic link that points at nothing still saves the settings") {
        val dir = newDir()
        val link = dir.resolve(USER_SETTINGS_FILE).createSymbolicLinkPointingTo(dir.resolve("missing.json"))

        TestSettingsStore(dir).get() shouldBe TestSettings()

        link.exists() shouldBe true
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
