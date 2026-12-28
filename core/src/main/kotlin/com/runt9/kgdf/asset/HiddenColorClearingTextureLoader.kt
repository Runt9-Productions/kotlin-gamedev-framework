package com.runt9.kgdf.asset

import com.badlogic.gdx.assets.AssetManager
import com.badlogic.gdx.assets.loaders.FileHandleResolver
import com.badlogic.gdx.assets.loaders.TextureLoader
import com.badlogic.gdx.files.FileHandle
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.TextureData
import com.badlogic.gdx.graphics.glutils.FileTextureData

private const val TRANSPARENT_BLACK = 0

/**
 * Clears the hidden color of an image's fully transparent pixels as it loads. Image editors differ in the color they
 * store there, and linear filtering blends it into the edges of the image as a haze.
 *
 * Texture data the caller supplies, and compressed formats (ETC1, KTX), load as they are.
 *
 * Wrong for an image whose hidden color is meant to be there: premultiplied alpha, edges bled by a texture packer, or
 * data for a shader. Give such a file libGDX's own loader before it loads:
 * `assetStorage.setLoader<Texture>(path) { TextureLoader(assetStorage.fileResolver) }`.
 */
class HiddenColorClearingTextureLoader(resolver: FileHandleResolver) : TextureLoader(resolver) {
    override fun loadAsync(manager: AssetManager, fileName: String, file: FileHandle, parameter: TextureParameter?) {
        val clearedParameter = TextureParameter()
        clearedParameter.texture = parameter?.texture
        clearedParameter.textureData = parameter?.textureData ?: loadCleared(file, parameter)
        super.loadAsync(manager, fileName, file, clearedParameter)
    }

    private fun loadCleared(file: FileHandle, parameter: TextureParameter?): TextureData {
        val data = TextureData.Factory.loadFromFile(file, parameter?.format, parameter?.genMipMaps ?: false)
        if (data !is FileTextureData) return data

        data.prepare()
        val pixmap = data.consumePixmap()
        pixmap.clearHiddenColor()
        // The texture disposes the pixmap once it has uploaded it.
        return FileTextureData(file, pixmap, data.format, data.useMipMaps())
    }
}

internal fun Pixmap.clearHiddenColor() {
    // Under the default blending, drawing a transparent pixel changes nothing.
    blending = Pixmap.Blending.None

    repeat(height) { y ->
        repeat(width) { x ->
            val alpha = getPixel(x, y) and 0xFF
            if (alpha == 0) drawPixel(x, y, TRANSPARENT_BLACK)
        }
    }
}
