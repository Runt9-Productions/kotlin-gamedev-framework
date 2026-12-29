package com.runt9.kgdf.util

import com.badlogic.gdx.utils.GdxRuntimeException
import com.runt9.kgdf.log.LogLevel
import com.runt9.kgdf.log.Logger
import com.runt9.kgdf.testsupport.capturingLogs
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.readText

class ReplaceFileTest : FunSpec({
    val logger = Logger("ReplaceFileTest")

    context("a file is replaced on an interrupted thread too") {
        withData(nameFn = { "forced to disk: $it" }, false, true) { forceToDisk ->
            val file = tempdir().toPath().resolve("file")

            Thread.currentThread().interrupt()
            try {
                replaceFile(file, "new".encodeToByteArray(), forceToDisk, logger)
            } finally {
                Thread.interrupted()
            }

            file.readText() shouldBe "new"
        }
    }

    // A directory in the file's place refuses the write in place as well, so only the warning shows it was tried.
    test("a refused move leads to a write in place") {
        val file = tempdir().toPath().resolve("file").createDirectory()

        capturingLogs(LogLevel.WARN) { logs ->
            shouldThrow<GdxRuntimeException> { replaceFile(file, "new".encodeToByteArray(), forceToDisk = false, logger) }

            logs.entries shouldHaveSize 1
        }
    }

    // The name is too long for any file system, so nothing is written into the working directory.
    test("a bare file name, which has no directory to create, gets as far as the write") {
        val file = Path.of("x".repeat(300))

        shouldThrow<GdxRuntimeException> { replaceFile(file, "new".encodeToByteArray(), forceToDisk = false, logger) }
    }
})
