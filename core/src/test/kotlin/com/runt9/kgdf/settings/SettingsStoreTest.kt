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
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.nio.file.Files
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
        dir.resolve("settings.json.tmp").createDirectory()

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
        dir.toFile().setWritable(false)

        try {
            capturingLogs(LogLevel.ERROR) { logs ->
                TestSettingsStore(dir).get() shouldBe recoverySettings

                logs.entries shouldHaveSize 1
            }
            dir.fileNames() shouldBe listOf(USER_SETTINGS_FILE)
            file.readText() shouldBe "not json"
        } finally {
            dir.toFile().setWritable(true)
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

    test("saving through a symbolic link updates the file it points at") {
        val dir = newDir()
        val linkedFile = dir.resolve("elsewhere").createDirectory().resolve("linked.json")
        linkedFile.writeText("{}")
        val link = dir.resolve(USER_SETTINGS_FILE).createSymbolicLinkPointingTo(linkedFile)

        TestSettingsStore(dir).save(TestSettings(uiScale = 3f))

        link.isSymbolicLink() shouldBe true
        linkedFile.readText() shouldContain "3.0"
    }

    test("the first start writes a settings file into a directory that does not exist yet") {
        val dir = newDir().resolve("company").resolve("title")

        TestSettingsStore(dir).get() shouldBe TestSettings()

        dir.resolve(USER_SETTINGS_FILE).exists() shouldBe true
    }

    test("saved settings are read by the next start, with nothing else left in the directory") {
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
