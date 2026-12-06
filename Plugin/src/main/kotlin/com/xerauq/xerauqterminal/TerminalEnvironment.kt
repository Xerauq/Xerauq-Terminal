package com.xerauq.xerauqterminal

import java.nio.file.Path

internal interface TerminalEnvironment {
    val privateDataDir: Path
    val nativeLibraryDir: Path?
    val supportsEditor: Boolean get() = false
    fun nativeLibrary(name: String): Path?
}
