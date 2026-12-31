package com.kurogane.dividend.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class MarketHttpTransportTest {
    private val endpoint = "/api/v1/notification-prices"
    private val body = """{"codes":["7203"],"market_data_date":"2026-12-30"}"""

    private class Connection(
        private val status: Int = 200,
        private val payload: String = """{"generation":"fresh"}""",
        private val retry: String? = null,
        private val started: CountDownLatch? = null,
        private val release: CountDownLatch? = null
    ) : HttpURLConnection(URL("https://example.com")) {
        val output = ByteArrayOutputStream()
        var disconnected = false
        override fun getResponseCode(): Int {
            started?.countDown()
            check(release?.await(5, TimeUnit.SECONDS) != false)
            return status
        }
        override fun getHeaderField(name: String?): String? = if (name.equals("Retry-After", true)) retry else null
        override fun getInputStream(): InputStream = ByteArrayInputStream(payload.toByteArray())
        override fun getOutputStream(): OutputStream = output
        override fun disconnect() { disconnected = true }
        override fun connect() {}
        override fun usingProxy() = false
    }

    private fun awaitWaiting(worker: Thread) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (worker.state != Thread.State.WAITING && System.nanoTime() < deadline) Thread.yield()
        assertEquals(Thread.State.WAITING, worker.state)
    }

    @Test fun overlappingIdenticalNotificationReadsUseOneHttpAcrossTransportsButNeverCacheTheNextRead() {
        val sharing = MarketRequestSharing()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        val first = Connection(payload = """{"generation":"first"}""", started = started, release = release)
        val fresh = Connection(payload = """{"generation":"new"}""")
        val factory: (URL) -> HttpURLConnection = {
            if (requests.incrementAndGet() == 1) first else fresh
        }
        val owner = MarketHttpTransport("https://example.com", factory, sharing)
        val waiter = MarketHttpTransport("https://example.com", factory, sharing)
        val a = AtomicReference<JSONObject>()
        val b = AtomicReference<JSONObject>()
        val error = AtomicReference<Throwable>()
        val t1 = thread {
            try { a.set(owner.postJson(endpoint, JSONObject(body))) } catch (failure: Throwable) { error.set(failure) }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val t2 = thread {
            try { b.set(waiter.postJson(endpoint, JSONObject(body))) } catch (failure: Throwable) { error.set(failure) }
        }
        try {
            awaitWaiting(t2)
            assertEquals(1, requests.get())
        } finally {
            release.countDown()
            t1.join(5_000)
            t2.join(5_000)
        }
        assertNull(error.get())
        assertEquals("first", a.get().getString("generation"))
        assertEquals("first", b.get().getString("generation"))
        a.get().put("generation", "mutated")
        assertEquals("first", b.get().getString("generation"))
        assertEquals("POST", first.requestMethod)
        assertEquals(JSONObject(body).toString(), first.output.toString(Charsets.UTF_8))
        assertTrue(first.disconnected)
        assertEquals("new", owner.postJson(endpoint, JSONObject(body)).getString("generation"))
        assertEquals(2, requests.get())
    }

    @Test fun differentPinsAndMutatingPostsNeverShareInFlight() {
        val sharing = MarketRequestSharing()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        val transport = MarketHttpTransport("https://example.com", {
            if (requests.incrementAndGet() == 1) Connection(started = started, release = release) else Connection()
        }, sharing)
        val failure = AtomicReference<Throwable>()
        val t1 = thread {
            try { transport.postJson(endpoint, JSONObject(body)) } catch (error: Throwable) { failure.set(error) }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        try {
            transport.postJson(endpoint, JSONObject(body).put("run_id", "2026-12-30"))
            transport.postJson(endpoint, JSONObject(body).put("market_data_date", "2027-01-04"))
            transport.postJson("/api/v1/feedback", JSONObject(body))
            transport.postJson("/api/v1/feedback", JSONObject(body))
            assertEquals(5, requests.get())
        } finally {
            release.countDown()
            t1.join(5_000)
        }
        assertNull(failure.get())
    }

    @Test fun evenIdenticalOverlappingFeedbackPostsAreNotCoalesced() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        val transport = MarketHttpTransport("https://example.com", {
            if (requests.incrementAndGet() == 1) Connection(started = started, release = release) else Connection()
        }, MarketRequestSharing())
        val failure = AtomicReference<Throwable>()
        val t1 = thread {
            try { transport.postJson("/api/v1/feedback", JSONObject(body)) }
            catch (error: Throwable) { failure.set(error) }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        try {
            transport.postJson("/api/v1/feedback", JSONObject(body))
            assertEquals(2, requests.get())
        } finally {
            release.countDown()
            t1.join(5_000)
        }
        assertNull(failure.get())
    }

    @Test fun identicalOverlappingErrorsRetainRetryAfterAndPermitImmediateNewAttempt() {
        val sharing = MarketRequestSharing()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        val first = Connection(status = 429, retry = "120", started = started, release = release)
        val transport = MarketHttpTransport("https://example.com", {
            if (requests.incrementAndGet() == 1) first else Connection()
        }, sharing)
        val a = AtomicReference<Throwable>()
        val b = AtomicReference<Throwable>()
        val t1 = thread {
            try { transport.postJson(endpoint, JSONObject(body)) } catch (error: Throwable) { a.set(error) }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val t2 = thread {
            try { transport.postJson(endpoint, JSONObject(body)) } catch (error: Throwable) { b.set(error) }
        }
        try {
            awaitWaiting(t2)
            assertEquals(1, requests.get())
        } finally {
            release.countDown()
            t1.join(5_000)
            t2.join(5_000)
        }
        for (error in listOf(a.get(), b.get())) {
            assertTrue(error is MarketHttpException)
            assertEquals(429, (error as MarketHttpException).status)
            assertEquals(120L, error.retryAfterSeconds)
        }
        assertTrue(first.disconnected)
        assertEquals("fresh", transport.postJson(endpoint, JSONObject(body)).getString("generation"))
        assertEquals(2, requests.get())
    }
}
