package com.github.noamm9.features.impl.dev

import com.github.noamm9.NoammAddons.MOD_ID
import com.github.noamm9.NoammAddons.MOD_NAME
import com.github.noamm9.NoammAddons.MOD_VERSION
import com.github.noamm9.NoammAddons.isCheat
import com.github.noamm9.NoammAddons.logger
import com.github.noamm9.compat.openUri
import com.github.noamm9.config.types.*
import com.github.noamm9.event.impl.GameStartEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.ui.notification.NotificationManager
import com.github.noamm9.utils.ThreadUtils
import com.github.noamm9.utils.network.WebUtils
import io.ktor.client.plugins.timeout
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import net.fabricmc.loader.api.FabricLoader
import java.net.URI
import java.nio.file.*
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.*
import java.util.concurrent.*
import kotlin.io.path.*

object UpdateChecker: Feature(
    "Checks this fork's GitHub for new releases or Action builds.",
    toggled = true
) {
    val source by DropdownSetting("Update Source", 0, listOf("Releases", "Action Builds")).withDescription("Releases checks the latest published GitHub release. Action Builds checks the latest successful build of the custom branch.")
    val autoUpdate by ToggleSetting("Auto Update").withDescription("Downloads new releases in the background and installs them when you close the game. Action builds are only announced: GitHub needs a login to download them.")
    val check by ButtonSetting("Check For Updates") { ThreadUtils.async { runCheck(true) } }.withDescription("Manually checks using the source selected above.")
    val openPage by ButtonSetting("Open Latest Build/Release") { openPage() }.withDescription("Opens the latest release or Actions run page in your browser.")

    private const val REPO = "MansHeree/NoammAddons"
    private const val RELEASE_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val ACTION_URL = "https://api.github.com/repos/$REPO/actions/workflows/custom-build.yml/runs?branch=custom&status=success&per_page=1"
    private val title = "$MOD_NAME $name"
    private var page: String? = null
    @Volatile private var pendingUpdate: PendingUpdate? = null

    override fun init() {
        register<GameStartEvent> {
            ThreadUtils.setTimeout(5000) {
                ThreadUtils.loop(TimeUnit.HOURS.toMillis(1), block = ::runCheck)
            }
        }

        ThreadUtils.addShutdownHook(::installUpdate)
    }

    suspend fun runCheck(manual: Boolean = false) = runCatching {
        logger.info("Checking for updates...")
        if (source.value == 0) checkReleases(manual) else checkActionBuilds(manual)

    }.onFailure {
        logger.error("UpdateChecker: failed to check for updates", it)
        if (manual) NotificationManager.push(title, "Failed to check for updates, see logs.")
    }

    private suspend fun checkReleases(manual: Boolean) {
        val release = WebUtils.getAs<Release>(RELEASE_URL).getOrThrow()
        page = release.html_url

        // (GitHub dates a release by the commit it was made from)
        if (! BuildInfo.isOlderThan(release.created_at)) {
            if (manual) NotificationManager.push(title, "You're already up to date ($MOD_VERSION).")
            return
        }

        if (autoUpdate.value && downloadUpdate(release.tag_name, release.assets)) return
        NotificationManager.push(title, "NoammAddons ${release.tag_name} is out, you're on an older build ($MOD_VERSION).", 6000L)
    }

    private suspend fun checkActionBuilds(manual: Boolean) {
        val latest = WebUtils.getAs<Action>(ACTION_URL).getOrThrow().workflow_runs.firstOrNull() ?: run {
            if (manual) NotificationManager.push(title, "There are no Action builds yet.")
            return
        }
        page = latest.html_url

        if (! BuildInfo.isOlderThan(latest.head_commit.timestamp)) {
            if (manual) NotificationManager.push(title, "You're already running the latest Action build.")
            return
        }

        NotificationManager.push(title, "A new Action build (${latest.head_sha.take(7)}): Open Latest Build/Release to download it.", 6000L)
    }

    private suspend fun downloadUpdate(version: String, assets: List<Asset>): Boolean {
        if (FabricLoader.getInstance().isDevelopmentEnvironment) return false

        return runCatching {
            if (pendingUpdate?.version == version) return@runCatching
            val jar = BuildInfo.currentJar ?: error("Not running from a jar. is this dev env?")

            val assetSuffix = "-@MINECRAFT_VERSION@-${if (isCheat) "cheat" else "legit"}.jar"
            val asset = assets.find { it.name.endsWith(assetSuffix) } ?: error("No *$assetSuffix asset for $version")

            val response = WebUtils.get(asset.browser_download_url) { timeout { requestTimeoutMillis = 300_000 } }.getOrThrow()
            if (! response.status.isSuccess()) error("HTTP ${response.status.value}-${response.status.description} downloading ${asset.name}")
            val bytes = response.bodyAsBytes()

            asset.digest?.removePrefix("sha256:")?.let { expected ->
                val actual = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
                if (! actual.equals(expected, true)) error("Checksum mismatch for ${asset.name}: expected $expected, got $actual")
            }

            val download = Files.createTempFile("$MOD_ID-update-", ".jar").apply { writeBytes(bytes) }
            pendingUpdate?.download?.deleteIfExists()
            pendingUpdate = PendingUpdate(version, download, jar, jar.resolveSibling(asset.name))
        }.onFailure {
            logger.error("UpdateChecker: failed to download $version", it)
        }.onSuccess {
            NotificationManager.push(title, "Downloaded NoammAddons $version, it will be installed when you close your game.", 6000L)
        }.isSuccess
    }

    fun installUpdate() {
        val update = pendingUpdate ?: return
        logger.info("$MOD_NAME-UpdateChecker: installing ${update.version} to ${update.target}")

        // windows keeps the running jar locked until the jvm dies so a process finishes the swap
        if (System.getProperty("os.name").startsWith("Windows")) {
            fun quote(path: Path) = "'${path.absolutePathString().replace("'", "''")}'"

            val script = buildList {
                add("Wait-Process -Id ${ProcessHandle.current().pid()} -ErrorAction SilentlyContinue")
                add("for (${'$'}i = 0; ${'$'}i -lt 40 -and (Test-Path -LiteralPath ${quote(update.current)}); ${'$'}i++) { Remove-Item -LiteralPath ${quote(update.current)} -Force -ErrorAction SilentlyContinue")
                add("Start-Sleep -Milliseconds 250 }")
                add("if (-not (Test-Path -LiteralPath ${quote(update.current)})) { Move-Item -LiteralPath ${quote(update.download)} -Destination ${quote(update.target)} -Force }")
            }

            ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", script.joinToString("; ")).start()
            return
        }

        Files.move(update.download, update.target, StandardCopyOption.REPLACE_EXISTING)
        if (update.current != update.target) update.current.deleteIfExists()
    }

    private fun openPage() {
        val releases = "https://github.com/$REPO/releases/latest"
        val actions = "https://github.com/$REPO/actions/workflows/custom-build.yml?query=branch%3Acustom"
        openUri(URI(page ?: (if (source.value == 0) releases else actions)))
    }

    @Serializable private data class Release(val tag_name: String, val html_url: String, val created_at: String, val assets: List<Asset> = emptyList())
    @Serializable private data class Asset(val name: String, val browser_download_url: String, val digest: String? = null)
    @Serializable private data class Action(val workflow_runs: List<Run>)
    @Serializable private data class Run(val head_sha: String, val html_url: String, val head_commit: Commit)
    @Serializable private data class Commit(val timestamp: String)
    private data class PendingUpdate(val version: String, val download: Path, val current: Path, val target: Path)

    object BuildInfo {
        val currentJar: Path?
            get() = FabricLoader.getInstance().getModContainer(MOD_ID).orElse(null)
                ?.origin?.paths?.singleOrNull()?.takeIf { it.isRegularFile() && it.extension == "jar" }

        /** When the commit this jar was built from was made (ms); 0 if the build couldn't tell. */
        val commitTime: Long

        init {
            val props = Properties()
            BuildInfo::class.java.classLoader.getResourceAsStream("build-info.properties")?.use(props::load)
            commitTime = props.getProperty("commit_time")?.toLongOrNull() ?: 0L
        }

        /** Whether a commit made at [time] (ISO 8601) is newer than this jar's. Never when this jar doesn't know its own. */
        fun isOlderThan(time: String) = commitTime > 0L && OffsetDateTime.parse(time).toInstant().toEpochMilli() > commitTime
    }
}