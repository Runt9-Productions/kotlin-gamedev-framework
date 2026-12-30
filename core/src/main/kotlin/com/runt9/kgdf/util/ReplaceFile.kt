package com.runt9.kgdf.util

import com.badlogic.gdx.utils.GdxRuntimeException
import com.runt9.kgdf.log.Logger
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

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
    // Null for a bare file name, which is in the working directory.
    file.parent?.toFile()?.mkdirs()
    try {
        replaceOrWriteInPlace(file, content, forceToDisk, logger)
    } catch (e: IOException) {
        throw GdxRuntimeException("Error writing file: $file", e)
    }
}

private fun replaceOrWriteInPlace(file: Path, content: ByteArray, forceToDisk: Boolean, logger: Logger) {
    // Replacing a link would leave the file it points at out of date.
    if (Files.isSymbolicLink(file)) {
        writeFile(file, content, forceToDisk)
        return
    }

    try {
        val newFile = file.resolveSibling("${file.fileName}.tmp")
        writeFile(newFile, content, forceToDisk)
        Files.move(newFile, file, ATOMIC_MOVE)
    } catch (e: IOException) {
        // A refused open is the first type and a refused move the second. A full disk fails the write with neither, and
        // writing in place then would empty the old file with no room for the new content.
        val wasRefused = e is FileNotFoundException || e is FileSystemException
        if (!wasRefused) throw e

        logger.warn(e) { "Could not replace $file, writing it in place" }
        writeFile(file, content, forceToDisk)
    }
}

/**
 * @param forceToDisk returns only once [content] is on the disk, so that a power loss cannot undo it afterwards. A crash of
 * the process alone never undoes a write that returned.
 */
internal fun writeFile(file: Path, content: ByteArray, forceToDisk: Boolean) {
    // A FileChannel would refuse to write on an interrupted thread.
    FileOutputStream(file.toFile()).use {
        it.write(content)
        if (forceToDisk) it.fd.sync()
    }
}

/**
 * Copies [content], read from [file], to the first free `<name>.unreadable-<n>` beside it, then calls [replace] to put
 * something else in place of [file]. When the copy fails, [replace] is not called, [file] is left alone
 * and no part of the copy stays.
 *
 * Never throws. A failure is added to [cause], and the returned sentence says how far this got, for the caller to log:
 *
 * `The file was copied to /data/settings.json.unreadable-1 and overwritten with the recovery settings.`
 *
 * @param whenReplaced ends the sentence after "The file was copied to ... and".
 * @param whenNotReplaced ends the sentence after "The file was copied to ..., but".
 */
internal fun replaceUndecodableFile(
    file: Path,
    content: ByteArray,
    cause: Exception,
    whenReplaced: String,
    whenNotReplaced: String,
    replace: () -> Unit
): String {
    var outcome = "The file could not be copied, so the next save overwrites it."
    try {
        val copy = unusedCopyFile(file)
        writeWholeFileOrNone(copy, content)
        outcome = "The file was copied to $copy, but $whenNotReplaced."
        replace()
        outcome = "The file was copied to $copy and $whenReplaced."
    } catch (e: Exception) {
        cause.addSuppressed(e)
    }

    return outcome
}

private fun writeWholeFileOrNone(newFile: Path, content: ByteArray) {
    // Throws if the name is taken, even by a link that points at nothing, so only a file created here is ever deleted.
    Files.createFile(newFile)
    try {
        writeFile(newFile, content, forceToDisk = true)
    } catch (e: IOException) {
        try {
            Files.delete(newFile)
        } catch (deleteFailure: IOException) {
            e.addSuppressed(deleteFailure)
        }
        throw e
    }
}

private fun unusedCopyFile(file: Path) = generateSequence(1) { it + 1 }
    .map { file.resolveSibling("${file.fileName}.unreadable-$it") }
    .first { !Files.exists(it) }
