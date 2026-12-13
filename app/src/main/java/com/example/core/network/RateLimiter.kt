package com.example.core.network

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.min

/**
 * Thread-safe token bucket bandwidth limiter shared across segments of a download (or globally).
 * Setting [bytesPerSecond] <= 0 disables throttling.
 */
class RateLimiter(
    @Volatile var bytesPerSecond: Long = 0L
) {
    private val mutex = Mutex()
    private var availableTokens: Double = 0.0
    private var lastRefillNanos: Long = System.nanoTime()

    suspend fun acquire(bytes: Int) {
        val rate = bytesPerSecond
        if (rate <= 0L || bytes <= 0) return

        var waitMillis = 0L
        mutex.withLock {
            val now = System.nanoTime()
            val elapsedSec = ((now - lastRefillNanos).coerceAtLeast(0L)) / 1_000_000_000.0
            lastRefillNanos = now
            val capacity = rate.toDouble().coerceAtLeast(bytes.toDouble())
            availableTokens = min(capacity, availableTokens + elapsedSec * rate.toDouble())

            if (availableTokens >= bytes) {
                availableTokens -= bytes
            } else {
                availableTokens -= bytes
                val deficit = -availableTokens
                waitMillis = ((deficit / rate.toDouble()) * 1000.0).toLong().coerceAtLeast(1L)
            }
        }
        if (waitMillis > 0L) {
            delay(waitMillis)
        }
    }

    fun reset() {
        availableTokens = 0.0
        lastRefillNanos = System.nanoTime()
    }
}
