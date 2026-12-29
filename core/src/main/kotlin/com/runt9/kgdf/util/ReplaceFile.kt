package com.runt9.kgdf.util

import com.badlogic.gdx.utils.GdxRuntimeException
import com.runt9.kgdf.log.Logger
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
 * Writes [content] to a temporary file beside [file] and moves it over [file], creating the directory if needed.
 *
 * A crash leaves the old file or the new one whole, except where the file has to be written in place: when it is a
 * symbolic link, or when a new file could not be opened beside it or moved over it. A crash or an error can then leave
 * part of a file. A temporary file left by a crash is overwritten by the next call.
 *
 * Two calls for the same [file] must not overlap, since they share the temporary file.
 *
 * @param forceToDisk see [writeFile].
 * @throws GdxRuntimeException if the file could not be written.
 */
internal fun replaceFile(file: Path, content: ByteArray, forceToDisk: Boolean, logger: Logger) {
    file.parent.toFile().mkdirs()
    try {
        replaceOrWriteInPlace(file, content, forceToDisk, logger)
    } catch (e: IOException) {
        throw GdxRuntimeException("Error writing file: $file", e)
    }
}

private fun replaceOrWriteInPlace(file: Path, content: ByteArray, forceToDisk: Boolean, logger: Logger) {
    // Replacing a link would leave the file it points at out of date.
    if (Files.isSymbolicLink(file)) {
        Files.write(file, content)
        return
    }

    try {
        val newFile = file.resolveSibling("${file.fileName}.tmp")
        writeFile(newFile, content, forceToDisk)
        Files.move(newFile, file, ATOMIC_MOVE)
    } catch (e: FileSystemException) {
        // Only a refused open or move is this type. A full disk fails the write with a plain IOException, and writing in
        // place then would empty the old file with no room for the new content.
        logger.warn(e) { "Could not replace $file, writing it in place" }
        Files.write(file, content)
    }
}

/**
 * @param forceToDisk returns only once [content] is on the disk, so that a power loss cannot undo it afterwards. A crash of
 * the process alone never undoes a write that returned.
 */
internal fun writeFile(file: Path, content: ByteArray, forceToDisk: Boolean) {
    FileChannel.open(file, CREATE, WRITE, TRUNCATE_EXISTING).use {
        val remaining = ByteBuffer.wrap(content)
        while (remaining.hasRemaining()) {
            it.write(remaining)
        }

        if (forceToDisk) it.force(true)
    }
}
