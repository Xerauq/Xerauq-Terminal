package com.xerauq.xerauqterminal

import java.io.DataOutputStream
import java.io.OutputStream


internal data class PtyViewport(val rows: Int, val columns: Int) {
    init {
        require(rows in 1..65535 && columns in 1..65535)
    }
}

internal object PtyV2Protocol {
    const val VERSION = "xerauq-pty-v2 protocol 1"
    private const val MAX_DATA = 65536
    fun writeInput(stream: OutputStream, data: ByteArray) {
        val out = DataOutputStream(stream)
        var offset = 0
        while (offset < data.size) {
            val count = minOf(MAX_DATA, data.size - offset)
            out.writeByte('D'.code)
            out.writeInt(count)
            out.write(data, offset, count)
            offset += count
        }
        out.flush()
    }

    fun writeResize(stream: OutputStream, size: PtyViewport) {
        val out = DataOutputStream(stream)
        out.writeByte('R'.code)
        out.writeInt(4)
        out.writeShort(size.rows)
        out.writeShort(size.columns)
        out.flush()
    }
}
