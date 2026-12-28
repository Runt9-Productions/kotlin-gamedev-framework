package com.runt9.kgdf.asset

import com.badlogic.gdx.Application
import com.badlogic.gdx.Files
import com.badlogic.gdx.Gdx
import com.badlogic.gdx.Graphics
import com.badlogic.gdx.assets.loaders.TextureLoader.TextureParameter
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Files
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.glutils.PixmapTextureData
import com.badlogic.gdx.utils.GdxNativesLoader
import com.kotcrab.vis.ui.VisUI
import com.runt9.kgdf.async.AsyncFactory
import com.runt9.kgdf.inject.Injector
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.concurrent.shouldCompleteWithin
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import ktx.assets.async.AssetStorage
import ktx.async.KtxAsync
import ktx.inject.Context
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.time.Duration.Companion.seconds

private const val HIDDEN_WHITE = 0xFFFFFF00.toInt()
private const val FAINT_WHITE = 0xFFFFFF01.toInt()
private const val OPAQUE_RED = 0xFF0000FF.toInt()

// VisUI's jar holds one skin at two scales. The small one stands in for a game's skin, and the sheet of the large one
// for an image the game loads.
private const val SKIN_FOLDER = "com/kotcrab/vis/ui/skin/x1/"
private const val SKIN_SHEET = "${SKIN_FOLDER}uiskin.png"
private const val IMAGE = "com/kotcrab/vis/ui/skin/x2/uiskin.png"

/** Serves [SKIN_FOLDER] as the `skin/` folder a game ships. */
private class FilesWithSkin(private val files: Files = Lwjgl3Files()) : Files by files {
    override fun internal(path: String) = files.internal(path.replace(Regex("^skin/"), SKIN_FOLDER))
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

private fun isHiddenColor(pixel: Int) = pixel != 0 && pixel and 0xFF == 0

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
        Gdx.graphics = stub<Graphics>()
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

    fun loadTexture(parameter: TextureParameter? = null): Texture = onRenderingThread { assets.loadSync(IMAGE, parameter) }

    test("only fully transparent pixels lose their color") {
        val pixmap = Pixmap(3, 1, Pixmap.Format.RGBA8888)
        pixmap.blending = Pixmap.Blending.None
        pixmap.drawPixel(0, 0, HIDDEN_WHITE)
        pixmap.drawPixel(1, 0, FAINT_WHITE)
        pixmap.drawPixel(2, 0, OPAQUE_RED)
        // The blending a pixmap has when it is loaded from a file.
        pixmap.blending = Pixmap.Blending.SourceOver

        pixmap.clearHiddenColor()

        pixmap.pixels.toPixels() shouldBe listOf(0, FAINT_WHITE, OPAQUE_RED)
        pixmap.dispose()
    }

    test("an image loaded after the skin is uploaded without its hidden color") {
        val expectedPixels = pixelsWithHiddenColor(IMAGE).map { pixel -> if (isHiddenColor(pixel)) 0 else pixel }
        loadSkin()
        uploads.clear()

        loadTexture()

        // Compared as a Boolean: the failure message would otherwise print every pixel.
        (uploads.single() == expectedPixels) shouldBe true
    }

    test("the skin's sheet is uploaded as it is in the file") {
        val expectedPixels = pixelsWithHiddenColor(SKIN_SHEET)

        loadSkin()

        (uploads.single() == expectedPixels) shouldBe true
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
})
