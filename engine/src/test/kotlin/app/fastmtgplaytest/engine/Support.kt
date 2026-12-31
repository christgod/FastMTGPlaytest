package app.fastmtgplaytest.engine

import java.io.File

object Support {
    val dir = File(System.getProperty("java.io.tmpdir"), "playtest-${ProcessHandle.current().pid()}")

    fun start() {
        if (Engine.ready) return
        dir.mkdirs()
        Runtime.getRuntime().addShutdownHook(Thread { dir.deleteRecursively() })
        Engine.unpack({ File(System.getProperty("forge.data")).inputStream() }, dir, "test")
        Engine.start(dir)
        TestDecks.skipPauses()
    }
}
