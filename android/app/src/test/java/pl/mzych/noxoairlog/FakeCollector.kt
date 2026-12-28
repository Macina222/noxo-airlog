package pl.mzych.noxoairlog

import android.content.SharedPreferences
import org.junit.After
import pl.mzych.noxoairlog.data.PurifierControl
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** For tests of data/Control.kt and what is built on it: a small local server that answers like collector/control.py. */
abstract class CollectorTest {
    protected class Request(val line: String, val headers: Map<String, String>, val body: String)

    protected val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    protected val requests = CopyOnWriteArrayList<Request>()
    protected var status = 200
    protected var answer = "{}"
    /** Set it when the answer depends on the request. */
    protected var respond: (Request) -> Pair<Int, String> = { status to answer }
    protected var duringRequest = {}

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    val line = input.readLine()
                    val headers = generateSequence { input.readLine()?.takeIf { it.isNotEmpty() } }
                        .associate { it.substringBefore(":").lowercase() to it.substringAfter(":").trim() }
                    val body = CharArray(headers["content-length"]?.toInt() ?: 0)
                    var read = 0
                    while (read < body.size) read += input.read(body, read, body.size - read)
                    val request = Request(line, headers, String(body))
                    requests += request
                    duringRequest()
                    val (status, answer) = respond(request)
                    socket.getOutputStream().write(
                        "HTTP/1.1 $status X\r\nContent-Length: ${answer.length}\r\nConnection: close\r\n\r\n$answer".toByteArray())
                }
            }
        }
    }

    @After fun close() = server.close()

    /** SharedPreferences that keeps its strings in [saved]. */
    protected val saved = mutableMapOf<String, String>()
    protected val prefs: SharedPreferences = fake { name, args ->
        when (name) {
            "getString" -> saved[args[0]] ?: args[1]
            "edit" -> editor
            else -> error(name)
        }
    }
    private val editor: SharedPreferences.Editor by lazy {
        fake { name, args ->
            when (name) {
                "putString" -> editor.also { saved[args[0] as String] = args[1] as String }
                "remove" -> editor.also { saved.remove(args[0]) }
                "commit" -> true
                "apply" -> null
                else -> error(name)
            }
        }
    }

    private inline fun <reified T> fake(crossinline call: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        } as T

    protected var demo = false
    protected var nextAlarm: Long? = null
    protected var url = "http://127.0.0.1:${server.localPort}"

    /** A new one on the same preferences = the app started again. */
    protected fun newControl() = PurifierControl(prefs, { url }, { demo }, "Pixel 11 Pro", { nextAlarm })

    protected fun pairedWith(key: String) = prefs.edit().putString("key", key).commit()
}
