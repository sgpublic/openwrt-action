package openwrt

import com.github.dockerjava.api.DockerClient
import com.github.dockerjava.api.async.ResultCallback
import com.github.dockerjava.api.model.Frame
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.UncheckedIOException

/** The Gradle daemon does not itself have a controlling terminal. */
internal object Terminal {
    private fun stty(tty: File, vararg args: String): String {
        val process = ProcessBuilder(listOf("stty") + args)
            .redirectInput(tty)
            .redirectErrorStream(true)
            .start()
        val result = String(process.inputStream.readAllBytes()).trim()
        if (process.waitFor() != 0) throw IOException("stty: $result")
        return result
    }

    fun attach(client: DockerClient, id: String) {
        val tty = File(System.getenv("OPENWRT_TTY"))
        val settings = stty(tty, "-g")
        val size = stty(tty, "size").split(" ")
        val rows = size[0].toInt()
        val cols = size[1].toInt()
        client.resizeContainerCmd(id)
            .withSize(if (rows > 0) rows else 24, if (cols > 0) cols else 80)
            .exec()
        try {
            FileInputStream(tty).use { input ->
                FileOutputStream(tty).use { output ->
                    object : ResultCallback.Adapter<Frame>() {
                        override fun onNext(frame: Frame) {
                            try {
                                output.write(frame.payload)
                            } catch (e: IOException) {
                                throw UncheckedIOException(e)
                            }
                        }
                    }.use { callback ->
                        stty(tty, "raw", "-echo")
                        client.attachContainerCmd(id)
                            .withLogs(true)
                            .withFollowStream(true)
                            .withStdIn(input)
                            .withStdOut(true)
                            .withStdErr(true)
                            .exec(callback)
                            .awaitCompletion()
                    }
                }
            }
        } finally {
            stty(tty, settings)
        }
    }
}
