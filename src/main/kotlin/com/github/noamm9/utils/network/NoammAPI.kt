package com.github.noamm9.utils.network

import com.github.noamm9.utils.ChatUtils
import com.github.noamm9.utils.ThreadUtils
import com.github.noamm9.utils.network.data.*
import io.ktor.client.call.body
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicLong

object NoammAPI {
    const val BASE_URL = "https://api.noamm.org"
    @Volatile private var sessionExpired = false

    private val dungeonStatsSemaphore = Semaphore(MAX_CONCURRENT_DUNGEON_REQUESTS)
    private val dungeonStatsStartMutex = Mutex()
    private val dungeonStatsRateLimitedUntil = AtomicLong()
    private var lastDungeonStatsRequestAt = 0L

    suspend fun getDungeonStats(uuid: String) = dungeonStatsSemaphore.withPermit {
        dungeonStatsStartMutex.withLock {
            val nextRequestAt = maxOf(
                lastDungeonStatsRequestAt + DUNGEON_REQUEST_INTERVAL_MS,
                dungeonStatsRateLimitedUntil.get()
            )
            val wait = (nextRequestAt - System.currentTimeMillis()).coerceAtLeast(0L)
            if (wait > 0) delay(wait)
            lastDungeonStatsRequestAt = System.currentTimeMillis()
        }

        apiRequest<DungeonStats>("/hypixel/dungeonstats/$uuid").also { result ->
            if (result.exceptionOrNull() is NoammAPIException.RateLimited) {
                dungeonStatsRateLimitedUntil.accumulateAndGet(
                    System.currentTimeMillis() + RATE_LIMIT_COOLDOWN_MS,
                    ::maxOf
                )
            }
        }
    }
    suspend fun getSecrets(uuid: String) = apiRequest<Long>("/hypixel/secrets/$uuid")
    suspend fun getRtca(name: String) = apiRequest<RtcaData>("/hypixel/rtca/$name")
    suspend fun getStorage(uuid: String) = apiRequest<StorageData>("/hypixel/storage/$uuid")

    private suspend inline fun <reified T> apiRequest(path: String): Result<T> {
        if (ApiAuth.token == null) {
            if (ApiAuth.keyPairUnavailable && ! sessionExpired) {
                ThreadUtils.scheduledTask(6000) { sessionExpired = false }
                ChatUtils.modMessage("§cFailed to authenticate with Mojang, your session is probably expired. §fRestart your game to fix it.")
                sessionExpired = true
            }
            return Result.failure(NoammAPIException.Unauthorized("auth token is null"))
        }

        val result = WebUtils.get("$BASE_URL$path") { header("Authorization", "Bearer ${ApiAuth.token}") }
        if (result.isFailure) return Result.failure(result.exceptionOrNull() !!)

        val res = result.getOrThrow()
        if (! res.status.isSuccess()) {
            val exception = when (res.status) {
                HttpStatusCode.TooManyRequests -> NoammAPIException.RateLimited()
                HttpStatusCode.BadGateway -> NoammAPIException.ApiUnavailable()
                HttpStatusCode.Unauthorized -> NoammAPIException.Unauthorized(res.bodyAsText())
                HttpStatusCode.Forbidden -> NoammAPIException.Forbidden(res.bodyAsText())
                else -> IOException("HTTP ${res.status.value}: ${res.bodyAsText()}")
            }

            return Result.failure(exception)
        }

        return runCatching { res.body() }
    }

    sealed class NoammAPIException(message: String): Exception(message) {
        class RateLimited: NoammAPIException("Hypixel API rate limit reached, try again later")
        class ApiUnavailable(message: String = "API is currently unavailable"): NoammAPIException(message)
        class Unauthorized(message: String): NoammAPIException(message)
        class Forbidden(message: String): NoammAPIException(message)
    }

    private const val MAX_CONCURRENT_DUNGEON_REQUESTS = 2
    private const val DUNGEON_REQUEST_INTERVAL_MS = 1_000L
    private const val RATE_LIMIT_COOLDOWN_MS = 30_000L
}
