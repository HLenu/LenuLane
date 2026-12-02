package net.steampp.wattkit.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The DoH fallback chain used to query providers one after another, so a blocked endpoint cost
 * its full timeout before the next one was even tried. These tests pin the staggered race that
 * replaced it: the primary gets a short head start, then the rest run in parallel and the first
 * non-empty answer wins.
 */
class DoHProviderRaceTest {
    private val primary = DoHProvider.DNSPOD
    private val alternate = DoHProvider.ALIDNS
    private val lastResort = DoHProvider.QIHOO360

    private fun answer(source: String) = Triple(listOf("203.0.113.7"), source, 60)

    @Test
    fun fastPrimaryAnswerDoesNotQueryAlternates() {
        val invoked = Collections.synchronizedList(mutableListOf<DoHProvider>())
        val result = DoHResolver.raceProviderQueries(
            listOf(primary, alternate, lastResort),
            staggerMs = 300,
            totalMs = 2_000
        ) { provider ->
            invoked += provider
            if (provider == primary) answer("primary") else null
        }

        assertEquals("primary", result?.second)
        assertEquals(listOf(primary), invoked)
    }

    @Test
    fun stalledPrimaryEscalatesAndFirstAnswerWins() {
        val alternateReached = CountDownLatch(1)
        val startedAt = System.nanoTime()
        val result = DoHResolver.raceProviderQueries(
            listOf(primary, alternate, lastResort),
            staggerMs = 150,
            totalMs = 3_000
        ) { provider ->
            when (provider) {
                primary -> {
                    Thread.sleep(1_500)
                    null
                }
                alternate -> {
                    alternateReached.countDown()
                    Thread.sleep(100)
                    answer("alternate")
                }
                else -> {
                    Thread.sleep(1_500)
                    null
                }
            }
        }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)

        assertEquals("alternate", result?.second)
        assertTrue("alternate should have been consulted", alternateReached.await(1, TimeUnit.SECONDS))
        assertTrue("race must not wait for the stalled primary, took ${elapsedMs}ms", elapsedMs < 1_200)
    }

    @Test
    fun failingPrimaryEscalatesWithoutWaitingForTheStaggerWindow() {
        val startedAt = System.nanoTime()
        val result = DoHResolver.raceProviderQueries(
            listOf(primary, alternate),
            staggerMs = 2_000,
            totalMs = 3_000
        ) { provider ->
            if (provider == primary) null else answer("alternate")
        }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)

        assertEquals("alternate", result?.second)
        assertTrue("early failure must not wait for the stagger, took ${elapsedMs}ms", elapsedMs < 1_000)
    }

    @Test
    fun everyProviderFailingReturnsNullInsteadOfBlocking() {
        val startedAt = System.nanoTime()
        val result = DoHResolver.raceProviderQueries(
            listOf(primary, alternate, lastResort),
            staggerMs = 100,
            totalMs = 2_000
        ) { null }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)

        assertNull(result)
        assertTrue("all-failure path should exit immediately, took ${elapsedMs}ms", elapsedMs < 1_000)
    }

    @Test
    fun deadlineBoundsEveryProviderHanging() {
        val startedAt = System.nanoTime()
        val result = DoHResolver.raceProviderQueries(
            listOf(primary, alternate, lastResort),
            staggerMs = 50,
            totalMs = 400
        ) { _ ->
            Thread.sleep(5_000)
            null
        }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)

        assertNull(result)
        assertTrue("deadline must cut the race off, took ${elapsedMs}ms", elapsedMs < 1_500)
    }

    @Test
    fun emptyProviderListResolvesToNothing() {
        assertNull(DoHResolver.raceProviderQueries(emptyList(), totalMs = 100) { answer("never") })
    }
}
