package pl.mzych.noxoairlog

import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.PairMethod.CODE
import pl.mzych.noxoairlog.data.PairMethod.REMOTE

class PairingTest : CollectorTest() {
    private val flow = PairingFlow(newControl(), pollMs = 10)
    private var finish = mutableListOf<Pair<Int, String>>()

    init {
        respond = { r ->
            if ("method" in r.body) status to (if (status == 200) """{"id": "p1", "expires_in": 60}""" else answer)
            else if (finish.size > 1) finish.removeAt(0) else finish.single()
        }
    }

    private val waiting = 202 to """{"waiting": true}"""
    private val done = 200 to """{"key": "k"}"""

    @Test fun pressOnTheRemotePairs() = runBlocking {
        finish = mutableListOf(waiting, waiting, done)
        flow.start(REMOTE)
        assertEquals(PairStep.Paired, flow.step)
        assertEquals("k", saved["key"])
        assertEquals(4, requests.size)
    }

    /** The phone switched networks, or Tailscale woke up: the press may still come. */
    @Test fun shortConnectionLossDoesNotEndThePairing() = runBlocking {
        finish = mutableListOf(waiting)
        val job = launch { flow.start(REMOTE) }
        while (requests.size < 2) delay(5)
        val good = url
        url = "http://127.0.0.1:1"
        delay(100)
        assertTrue(flow.step is PairStep.Waiting)
        finish = mutableListOf(done)
        url = good
        job.join()
        assertEquals(PairStep.Paired, flow.step)
    }

    @Test fun timeThatRanOut() = runBlocking {
        finish = mutableListOf(410 to """{"error": "pairing expired, start again"}""")
        flow.start(REMOTE)
        assertEquals(PairStep.Failed(REMOTE, "The time ran out.", useRemote = false), flow.step)
    }

    @Test fun purifierThatIsOff() = runBlocking {
        status = 409
        answer = """{"error": "the purifier is off, turn it on first"}"""
        flow.start(REMOTE)
        assertEquals(PairStep.Failed(REMOTE, "The purifier is off, turn it on first.", useRemote = false), flow.step)
    }

    @Test fun wrongCodeCanBeTriedAgain() = runBlocking {
        flow.start(CODE)
        val before = flow.step as PairStep.Waiting
        assertEquals(CODE, before.method)
        finish = mutableListOf(400 to """{"error": "wrong code, tries left: 3"}""")
        flow.enter("000000")
        assertEquals(before.copy(problem = "Wrong code, tries left: 3."), flow.step)
        finish = mutableListOf(done)
        flow.enter("123456")
        assertEquals(PairStep.Paired, flow.step)
    }

    @Test fun lostConnectionKeepsTheCode() = runBlocking {
        flow.start(CODE)
        url = "http://127.0.0.1:1"
        flow.enter("123456")
        assertEquals("Can't reach the collector. Check that Tailscale is on.", (flow.step as PairStep.Waiting).problem)
    }

    @Test fun tooManyWrongCodesLeaveTheRemote() = runBlocking {
        flow.start(CODE)
        finish = mutableListOf(429 to """{"error": "too many wrong codes, try again in 15 minutes"}""")
        flow.enter("000000")
        assertEquals(PairStep.Failed(CODE, "Too many wrong codes, try again in 15 minutes.", useRemote = true), flow.step)
    }

    @Test fun tooManyTriesWithTheRemoteDoNotOfferTheRemote() = runBlocking {
        status = 429
        answer = """{"error": "too many tries with the remote, use a code or try again in an hour"}"""
        flow.start(REMOTE)
        assertEquals(PairStep.Failed(REMOTE, "Too many tries with the remote, use a code or try again in an hour.", useRemote = false), flow.step)
    }

    /** With Tailscale off the request is not sent at all (NO_TAILSCALE). */
    @Test fun tailscaleOffForAMomentDoesNotEndThePairing() = runBlocking {
        finish = mutableListOf(waiting)
        val job = launch { flow.start(REMOTE) }
        while (requests.size < 2) delay(5)
        val good = url
        url = "http://192.0.2.1:8000"
        delay(100)
        assertTrue(flow.step is PairStep.Waiting)
        finish = mutableListOf(done)
        url = good
        job.join()
        assertEquals(PairStep.Paired, flow.step)
    }

    @Test fun closingTheSheetStopsAsking() = runBlocking {
        finish = mutableListOf(waiting)
        val job = launch { flow.start(REMOTE) }
        while (requests.size < 3) delay(5)
        job.cancel()
        job.join()
        val asked = requests.size
        delay(100)
        assertEquals(asked, requests.size)
    }

    /** Rotating the phone makes a new PurifierControl while the sheet is open. */
    @Test fun rotationReplacesThisPhonesPairing() = runBlocking {
        flow.start(CODE)
        PairingFlow(newControl()).start(CODE)
        assertEquals("p1", JSONObject(requests.last().body).getString("id"))
    }

    /** "Use a code" before the remote's start has answered: the collector already counts it as a pairing. */
    @Test fun switchingToTheCodeWaitsForTheInterruptedStart() = runBlocking {
        val go = CountDownLatch(1)
        duringRequest = { if (requests.size == 1) go.await() }
        val remote = launch { flow.start(REMOTE) }
        while (requests.isEmpty()) delay(5)
        remote.cancel()
        val code = launch { flow.start(CODE) }
        delay(100)
        go.countDown()
        code.join()
        assertEquals("p1", JSONObject(requests.last().body).getString("id"))
        assertEquals(CODE, (flow.step as PairStep.Waiting).method)
    }

    @Test fun lateFailureOfTheRemoteDoesNotReplaceTheCode() = runBlocking {
        val asked = CountDownLatch(1)
        val go = CountDownLatch(1)
        val before = respond
        respond = { r ->
            if ("method" in r.body) before(r)
            else { asked.countDown(); go.await(); 410 to """{"error": "pairing expired, start again"}""" }
        }
        val remote = launch { flow.start(REMOTE) }
        while (asked.count > 0) delay(5)
        remote.cancel()
        val code = launch { flow.start(CODE) }
        delay(50)
        go.countDown()
        remote.join()
        code.join()
        assertEquals(CODE, (flow.step as? PairStep.Waiting)?.method)
    }
}
