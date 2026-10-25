package com.github.noamm9.utils.network

import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.event.EventBus
import com.github.noamm9.event.impl.ChatMessageEvent
import com.github.noamm9.utils.*
import com.github.noamm9.utils.JsonUtils.getString
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.location.LocationUtils
import com.github.noamm9.utils.network.cache.*
import com.github.noamm9.utils.network.data.DungeonStats
import com.github.noamm9.utils.network.data.MojangData
import com.github.noamm9.websocket.WebSocket
import kotlinx.coroutines.delay
import kotlinx.serialization.json.jsonObject
import java.util.*
import java.util.concurrent.*

import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.*
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray

object ProfileUtils {
    private const val mowojang = "https://mowojang.matdoes.dev/"
    private val apiCooldowns = ConcurrentHashMap<String, Long>()

    private val nameToUuidApis = listOf(
        "https://mowojang.matdoes.dev/",
        "https://api.minecraftservices.com/minecraft/profile/lookup/name/",
        "https://api.mojang.com/users/profiles/minecraft/"
    )

    private val uuidToNameApis = listOf(
        "https://mowojang.matdoes.dev/",
        "https://sessionserver.mojang.com/session/minecraft/profile/",
        "https://mc-api.io/name/",
    )

    suspend fun getUUIDbyName(name: String): Result<MojangData> {
        val key = name.lowercase()
        MojangCache.check(key, "$name not found")?.let { return it }
        var definitiveNotFound = false

        for (api in nameToUuidApis) {
            if (System.currentTimeMillis() < (apiCooldowns[api] ?: 0L)) continue

            val result = WebUtils.getAs<String>(api + key)
            if (result.isFailure) {
                val msg = result.exceptionOrNull()?.message ?: ""
                if (msg.contains("429")) {
                    apiCooldowns[api] = System.currentTimeMillis() + (5 * 60 * 1000)
                    continue
                }
                if (msg.containsOneOf("404", "204")) {
                    definitiveNotFound = true
                    break
                }
                continue
            }

            val response = catch { JsonUtils.json.parseToJsonElement(result.getOrThrow()).jsonObject } ?: continue
            val fetchedName = response.getString("name").takeUnless { it.isNullOrBlank() } ?: continue
            val uuid = response.getString("id").takeUnless { it.isNullOrBlank() } ?: continue

            val cleanUuid = uuid.replace("-", "")
            val data = MojangData(fetchedName, cleanUuid)
            MojangCache.addToCache(data)
            return Result.success(data)
        }

        if (definitiveNotFound) {
            return Result.failure<MojangData>(Exception("$name not found")).also { MojangCache.addFailedToCache(key) }
        }
        return Result.failure(NoammAPI.NoammAPIException.ApiUnavailable("Could not resolve $name"))
    }

    suspend fun getNameByUUID(uuid: UUID): Result<MojangData> {
        val key = uuid.toString().replace("-", "")
        MojangCache.check(key, "UUID not found")?.let { return it }
        var definitiveNotFound = false

        for (api in uuidToNameApis) {
            if (System.currentTimeMillis() < (apiCooldowns[api] ?: 0L)) continue

            val result = WebUtils.getAs<String>(api + key)
            if (result.isFailure) {
                val msg = result.exceptionOrNull()?.message ?: ""
                if (msg.contains("429")) {
                    apiCooldowns[api] = System.currentTimeMillis() + (5 * 60 * 1000)
                    continue
                }
                if (msg.containsOneOf("404", "204")) {
                    definitiveNotFound = true
                    break
                }
                continue
            }

            val response = catch { JsonUtils.json.parseToJsonElement(result.getOrThrow()).jsonObject } ?: continue
            val fetchedUuid = response.getString("id").takeUnless { it.isNullOrBlank() } ?: continue
            val fetchedName = response.getString("name").takeUnless { it.isNullOrBlank() } ?: continue

            val cleanUuid = fetchedUuid.replace("-", "")
            val data = MojangData(fetchedName, cleanUuid)
            MojangCache.addToCache(data)
            return Result.success(data)
        }

        if (definitiveNotFound) {
            return Result.failure<MojangData>(Exception("$key not found")).also { MojangCache.addFailedToCache(key) }
        }
        return Result.failure(NoammAPI.NoammAPIException.ApiUnavailable("Could not resolve $key"))
    }

    suspend fun getMojangBatched(uuids: Collection<UUID>): Result<List<MojangData>> = runCatching {
        val cached = uuids.map { it to MojangCache.getOrNull(it.toString().replace("-", "")) }

        val (hits, misses) = cached.partition { it.second != null }
        val data = hits.mapNotNull { it.second }
        if (misses.isEmpty()) return Result.success(data)

        val missingData = coroutineScope {
            val jobs = buildList {
                for (chunk in misses.chunked(100)) add(async {
                    val response = WebUtils.client.post(mowojang) {
                        header(HttpHeaders.ContentType, "application/json")
                        setBody(buildJsonArray { chunk.forEach { add(it.first.toString()) } })
                    }

                    if (! response.status.isSuccess() || response.status.value == 204) return@async null
                    val result = response.body<List<MojangData>>()
                    for (r in result) MojangCache.addToCache(r)
                    result
                })
            }

            jobs.awaitAll().filterNotNull().flatten()
        }

        return Result.success(data + missingData)
    }

    suspend fun getSecrets(playerName: String): Result<Long> {
        val name = playerName.lowercase()
        if (name == mc.user.name.lowercase() && DungeonListener.thePlayer?.isDead == false) {
            return getSecretsCMD()
        }

        SecretCache.check(name)?.let { return it }

        return getUUIDbyName(name).mapCatching { mojangData ->
            NoammAPI.getSecrets(mojangData.uuid).getOrThrow()
        }.apply {
            onSuccess { SecretCache.addToCache(name, it) }
            onFailure { error ->
                if (error is NoammAPI.NoammAPIException) return@onFailure
                SecretCache.addFailedToCache(name)
            }
        }
    }

    suspend fun getProfile(playerName: String): Result<DungeonStats> {
        val name = playerName.lowercase()
        ProfileCache.check(name)?.let { return it }
        MojangCache.clearFailed(name)

        return fetchProfile(name).apply {
            onSuccess { ProfileCache.addToCache(name, it) }
            onFailure { error ->
                if (isDefinitiveNameFailure(error.message)) ProfileCache.addFailedToCache(name)
            }
        }
    }

    suspend fun fetchProfile(playerName: String): Result<DungeonStats> {
        val name = playerName.lowercase()
        val mojangData = getUUIDbyName(name).getOrElse { return Result.failure(it) }
        val result = NoammAPI.getDungeonStats(mojangData.uuid)
        if (result.exceptionOrNull()?.message?.contains("HTTP 404") == true) return Result.success(DungeonStats())
        return result
    }

    internal fun isDefinitiveNameFailure(message: String?): Boolean {
        return message?.matches(Regex("^[A-Za-z0-9_]{1,16} not found$", RegexOption.IGNORE_CASE)) == true
    }

    // usually I don't like running commands in the background
    // but this one seems to behave exactly like /locraw.
    // meaning it does not affect the message spam cooldown
    suspend fun getSecretsCMD(): Result<Long> {
        if (! LocationUtils.inSkyblock) return Result.failure(Exception("Not in Skyblock"))
        _totalSecrets = null
        chatListener.register()
        ChatUtils.sendCommand("/secretcount")
        ThreadUtils.setTimeout(5000) { chatListener.unregister() }
        while (chatListener.isActive) delay(50)
        val secrets = _totalSecrets ?: return Result.failure(Exception("Secrets count command timed out"))
        SecretCache.addToCache(mc.user.name.lowercase(), secrets)
        return Result.success(secrets)
    }

    private val regex = Regex("^\\w+: \\d+$")
    private var _totalSecrets: Long? = null
    private val chatListener = EventBus.listener<ChatMessageEvent> {
        if (event.unformattedText == "Secret Counts:") return@listener event.cancel()
        if (! event.unformattedText.matches(regex)) return@listener
        event.isCanceled = true

        if (event.unformattedText.substringBefore(":") != mc.user.name) return@listener
        _totalSecrets = event.unformattedText.substringAfter(": ").toLongOrNull()
        WebSocket.send(mapOf("type" to "secretcount", "secrets" to _totalSecrets))
        ThreadUtils.scheduledTaskServer(5) { listener.unregister() }
    }
}
