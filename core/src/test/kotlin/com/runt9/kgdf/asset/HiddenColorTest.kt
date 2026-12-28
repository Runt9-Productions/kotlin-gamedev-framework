package com.runt9.kgdf.asset

import com.badlogic.gdx.Application
import com.badlogic.gdx.Files
import com.badlogic.gdx.Gdx
import com.badlogic.gdx.Graphics
import com.badlogic.gdx.assets.loaders.TextureLoader.TextureParameter
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Files
import com.badlogic.gdx.files.FileHandle
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.glutils.ETC1
import com.badlogic.gdx.graphics.glutils.ETC1TextureData
import com.badlogic.gdx.graphics.glutils.PixmapTextureData
import com.badlogic.gdx.utils.BufferUtils
import com.badlogic.gdx.utils.GdxNativesLoader
import com.kotcrab.vis.ui.VisUI
import com.runt9.kgdf.async.AsyncFactory
import com.runt9.kgdf.inject.Injector
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.concurrent.shouldCompleteWithin
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import ktx.assets.async.AssetStorage
import ktx.async.KtxAsync
import ktx.inject.Context
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream
import kotlin.time.Duration.Companion.seconds

private const val HIDDEN_WHITE = 0xFFFFFF00.toInt()

// VisUI's jar holds one skin at two scales. The small one stands in for a game's skin, and the sheet of the large one
// for an image the game loads and for the skin's second sheet.
private const val SKIN_FOLDER = "com/kotcrab/vis/ui/skin/x1/"
private const val SKIN_SHEET = "${SKIN_FOLDER}uiskin.png"
private const val IMAGE = "com/kotcrab/vis/ui/skin/x2/uiskin.png"
private const val COMPRESSED_IMAGE = "image.etc1"

private const val SECOND_SHEET_PAGE = """
second.png
size: 1024,512
format: RGBA8888
filter: Nearest,Nearest
repeat: none
"""

private class InMemoryFile(path: String, private val bytes: ByteArray) : FileHandle(path, Files.FileType.Internal) {
    override fun read() = bytes.inputStream()
    override fun exists() = true
    override fun length() = bytes.size.toLong()

    /** Finds its children through [Gdx.files], so that an atlas in memory can name a sheet that [FilesWithSkin] serves. */
    override fun parent() = object : FileHandle(super.parent().path(), Files.FileType.Internal) {
        override fun child(name: String): FileHandle = Gdx.files.internal("${path()}/$name")
    }
}

/** Serves [SKIN_FOLDER], with a second sheet added, as the `skin/` folder a game ships, and [COMPRESSED_IMAGE]. */
private class FilesWithSkin(private val files: Files = Lwjgl3Files()) : Files by files {
    override fun internal(path: String): FileHandle = when (val servedPath = path.replace(Regex("^skin/"), SKIN_FOLDER)) {
        "${SKIN_FOLDER}uiskin.atlas" -> {
            val atlas = files.internal(servedPath).readString() + SECOND_SHEET_PAGE
            InMemoryFile(servedPath, atlas.toByteArray())
        }
        "${SKIN_FOLDER}second.png" -> InMemoryFile(servedPath, files.internal(IMAGE).readBytes())
        COMPRESSED_IMAGE -> InMemoryFile(servedPath, emptyEtc1File())
        else -> files.internal(servedPath)
    }
}

/** An ETC1 file that is only its header: the size of what follows, then a header giving a width and height of 0. */
private fun emptyEtc1File(): ByteArray {
    val header = BufferUtils.newByteBuffer(ETC1.PKM_HEADER_SIZE)
    ETC1.formatHeader(header, 0, 0, 0)
    val headerBytes = ByteArray(ETC1.PKM_HEADER_SIZE) { index -> header.get(index) }

    val file = ByteArrayOutputStream()
    DataOutputStream(GZIPOutputStream(file)).use { output ->
        output.writeInt(headerBytes.size)
        output.write(headerBytes)
    }
    return file.toByteArray()
}

/**
 * Runs work on the calling thread. A synchronous load blocks its thread until the async half is done, so on a test
 * scheduler, which nobody can advance meanwhile, it would never return.
 */
private class InlineAsyncFactory : AsyncFactory() {
    override fun newAsyncContext(threadName: String): CoroutineDispatcher = Dispatchers.Unconfined
}

/** Every method does nothing and returns 0, false or null, except for what [onCall] sees. */
private inline fun <reified T> stub(crossinline onCall: (method: String, args: Array<Any?>) -> Unit = { _, _ -> }): T {
    val proxy = Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
        onCall(method.name, args ?: emptyArray())
        when (method.returnType) {
            Int::class.java -> 0
            Float::class.java -> 0f
            Boolean::class.java -> false
            else -> null
        }
    }
    return proxy as T
}

private fun ByteBuffer.toPixels(): List<Int> {
    val pixels = duplicate().order(ByteOrder.BIG_ENDIAN).asIntBuffer()
    return List(pixels.remaining()) { index -> pixels.get(index) }
}

private fun alphaOf(pixel: Int) = pixel and 0xFF

private fun isHiddenColor(pixel: Int) = pixel != 0 && alphaOf(pixel) == 0

/** The pixels stored in the image at [path], which must have hidden color for a test to say anything. */
private fun pixelsWithHiddenColor(path: String): List<Int> {
    val pixmap = Pixmap(Gdx.files.internal(path))
    val pixels = pixmap.pixels.toPixels()
    pixmap.dispose()

    withClue("$path has hidden color") { pixels.any(::isHiddenColor) shouldBe true }
    return pixels
}

class HiddenColorTest : FunSpec({
    lateinit var assets: AssetStorage
    val uploads = mutableListOf<List<Int>>()

    beforeSpec { GdxNativesLoader.load() }

    beforeTest {
        uploads.clear()
        Gdx.files = FilesWithSkin()
        Gdx.app = stub<Application>()
        Gdx.graphics = object : Graphics by stub<Graphics>() {
            // Lets a compressed image upload as it is; without the extension, libGDX decodes it first.
            override fun supportsExtension(extension: String) = true
        }
        Gdx.gl20 = stub<GL20> { method, args ->
            if (method == "glTexImage2D") uploads += (args.last() as ByteBuffer).toPixels()
        }
        Gdx.gl = Gdx.gl20

        Injector.overrideContext(Context())
        AssetConfig(InlineAsyncFactory())
        assets = Injector.inject()
    }

    afterTest {
        VisUI.dispose()
        Injector.restoreContext()
        Gdx.files = null
        Gdx.app = null
        Gdx.graphics = null
        Gdx.gl20 = null
        Gdx.gl = null
    }

    /** A load that never finishes ignores interrupts, so a Kotest test timeout would hang along with it. */
    fun <T> onRenderingThread(load: () -> T): T = shouldCompleteWithin(30.seconds) {
        KtxAsync.initiate()
        load()
    }

    fun loadSkin() = onRenderingThread { SkinLoader(assets).initializeSkin() }

    fun loadTexture(parameter: TextureParameter? = null, path: String = IMAGE): Texture =
        onRenderingThread { assets.loadSync(path, parameter) }

    test("an image loaded after the skin is uploaded without its hidden color, and otherwise as it is in the file") {
        val filePixels = pixelsWithHiddenColor(IMAGE)
        withClue("$IMAGE has pixels that are almost transparent") { filePixels.any { alphaOf(it) == 1 } shouldBe true }
        val expectedPixels = filePixels.map { pixel -> if (isHiddenColor(pixel)) 0 else pixel }
        loadSkin()
        uploads.clear()

        loadTexture()

        // Compared as a Boolean: the failure message would otherwise print every pixel.
        (uploads.single() == expectedPixels) shouldBe true
    }

    test("each of the skin's sheets is uploaded as it is in the file") {
        val expectedSheets = setOf(pixelsWithHiddenColor(SKIN_SHEET), pixelsWithHiddenColor(IMAGE))

        loadSkin()

        (uploads.toSet() == expectedSheets) shouldBe true
    }

    test("the caller's parameter still decides the format, the mipmaps and the texture loaded into") {
        val texture = Texture(Gdx.files.internal(SKIN_SHEET))
        val parameter = TextureParameter()
        parameter.format = Pixmap.Format.RGB565
        parameter.genMipMaps = true
        parameter.texture = texture

        val loaded = loadTexture(parameter)

        loaded shouldBeSameInstanceAs texture
        loaded.textureData.format shouldBe Pixmap.Format.RGB565
        loaded.textureData.useMipMaps() shouldBe true
    }

    test("texture data the caller supplies is uploaded in place of the file, as it is") {
        val pixmap = Pixmap(1, 1, Pixmap.Format.RGBA8888)
        pixmap.blending = Pixmap.Blending.None
        pixmap.drawPixel(0, 0, HIDDEN_WHITE)
        val parameter = TextureParameter()
        parameter.textureData = PixmapTextureData(pixmap, null, false, true)

        loadTexture(parameter)

        uploads.single() shouldBe listOf(HIDDEN_WHITE)
    }

    test("a compressed image loads as compressed data") {
        val loaded = loadTexture(path = COMPRESSED_IMAGE)

        loaded.textureData.shouldBeInstanceOf<ETC1TextureData>()
    }
})
