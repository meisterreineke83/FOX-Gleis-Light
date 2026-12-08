package io.github.lightbahn

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Die Version dieses Builds. Muss zu `versionName` in tool/lighttool.toml passen –
 * der GitHub-Build bricht ab, wenn beide auseinanderlaufen.
 */
internal const val APP_VERSION = "1.2.0"

private const val RELEASES_LATEST =
    "https://api.github.com/repos/meisterreineke83/FOX-Gleis-Light/releases/latest"

/** Höchstens so oft wird bei GitHub nachgesehen. */
internal const val UPDATE_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

@Serializable
private data class GitHubRelease(
    @SerialName("tag_name") val tagName: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
)

/** "v1.10.2" → [1, 10, 2]; Unlesbares wird 0. */
internal fun versionParts(version: String): List<Int> =
    version.trim().removePrefix("v").removePrefix("V")
        .substringBefore('-')
        .split('.')
        .map { it.toIntOrNull() ?: 0 }

/** true, wenn [candidate] neuer ist als [current] (Zahl für Zahl verglichen, nicht als Text). */
internal fun isNewerVersion(candidate: String, current: String): Boolean {
    val a = versionParts(candidate)
    val b = versionParts(current)
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(i) { 0 }
        val y = b.getOrElse(i) { 0 }
        if (x != y) return x > y
    }
    return false
}

/**
 * Fragt bei GitHub nach der neuesten veröffentlichten Version von Gleis.
 * Es wird nur die Versionsnummer abgerufen – keine Daten über dich oder dein Telefon.
 */
internal object UpdateChecker {
    private val client by lazy {
        HttpClient(OkHttp) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            install(HttpTimeout) {
                requestTimeoutMillis = 15_000
                connectTimeoutMillis = 10_000
            }
        }
    }

    /** @return die neueste Version ohne "v", oder null, wenn nichts zu erfahren war */
    suspend fun latestVersion(): String? = runCatching {
        val response = client.get(RELEASES_LATEST) {
            header("User-Agent", "FOX-Gleis-Light/$APP_VERSION")
            header("Accept", "application/vnd.github+json")
        }
        if (!response.status.isSuccess()) return@runCatching null
        val release: GitHubRelease = response.body()
        if (release.draft || release.prerelease || release.tagName.isBlank()) null
        else release.tagName.removePrefix("v")
    }.getOrNull()
}
