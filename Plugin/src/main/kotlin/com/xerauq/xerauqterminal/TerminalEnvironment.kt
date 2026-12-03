package com.xerauq.xerauqterminal

import java.nio.file.Path

internal interface TerminalEnvironment {
    val privateDataDir: Path
    val nativeLibraryDir: Path?
    fun nativeLibrary(name: String): Path?
}
