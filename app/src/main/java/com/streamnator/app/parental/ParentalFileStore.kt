package com.streamnator.app.parental

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files

class ParentalFileStore(filename: File) : ParentalStore {
    private val file = AtomicFile(filename)

    override fun read(): String? = try {
        file.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (error: FileNotFoundException) {
        val base = file.baseFile
        val candidates = listOf(base, File("${base.path}.bak"), File("${base.path}.new"))
        if (candidates.all { Files.notExists(it.toPath()) }) null else throw error
    }

    override fun write(data: String) {
        val output = file.startWrite()
        try {
            output.write(data.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: IOException) {
            file.failWrite(output)
            throw error
        }
    }
}
