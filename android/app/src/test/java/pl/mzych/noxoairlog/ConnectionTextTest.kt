package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.connectionMessage
import pl.mzych.noxoairlog.data.isTailscaleAddress
import java.io.FileNotFoundException
import java.net.ConnectException
import java.net.SocketTimeoutException

class ConnectionTextTest {
    private val tailscale = "http://100.109.88.89:8000"
    private val home = "http://192.168.1.20:8000"

    @Test fun saysWhatToTurnOn() {
        val e = ConnectException("Failed to connect to /100.109.88.89:8000")
        assertTrue(connectionMessage(e, online = false, vpn = false, url = tailscale).startsWith("This phone is offline"))
        assertTrue(connectionMessage(e, online = true, vpn = false, url = tailscale).startsWith("Tailscale is off on this phone"))
        assertTrue("on it" in connectionMessage(SocketTimeoutException(), online = true, vpn = true, url = tailscale))
        assertFalse("Tailscale" in connectionMessage(e, online = true, vpn = false, url = home))
    }

    /** HTTP errors and broken JSON: the collector is there, so Tailscale is not the problem. */
    @Test fun anOddAnswerIsNotALostConnection() {
        val text = connectionMessage(FileNotFoundException("$tailscale/api/now"), online = true, vpn = false, url = tailscale)
        assertEquals("The collector's answer can't be read. Check its address and that it is up to date.", text)
    }

    @Test fun tailscaleAddresses() {
        assertTrue(isTailscaleAddress("http://xperia.tail1234.ts.net:8000"))
        assertTrue(isTailscaleAddress("http://100.64.0.1:8000"))
        assertFalse(isTailscaleAddress("http://100.20.0.1:8000"))
        assertFalse(isTailscaleAddress("nonsense"))
    }
}
