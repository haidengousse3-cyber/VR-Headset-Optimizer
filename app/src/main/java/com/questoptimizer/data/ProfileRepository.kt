package com.questoptimizer.data

import android.content.Context
import android.util.AtomicFile
import com.questoptimizer.contract.GameProfile
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Application-scoped profile storage shared by the UI and automatic optimizer service. */
class ProfileRepository private constructor(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "game-profiles.json"))
    private val mutex = Mutex()

    // All reads and mutations are serialized. Cache after a successful read or committed write.
    private var cachedProfiles: Map<String, GameProfile>? = null

    suspend fun loadAll(): List<GameProfile> = withContext(Dispatchers.IO) {
        mutex.withLock {
            profiles().values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.appName })
        }
    }

    suspend fun getProfile(packageName: String): GameProfile? = withContext(Dispatchers.IO) {
        mutex.withLock { profiles()[packageName] }
    }

    suspend fun save(profile: GameProfile): Unit = withContext(Dispatchers.IO) {
        require(profile.packageName.isNotBlank()) { "A profile requires an app package name." }
        mutex.withLock {
            val current = profiles()
            if (current[profile.packageName] != profile) {
                commit(current + (profile.packageName to profile))
            }
        }
    }

    suspend fun delete(packageName: String): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = profiles()
            if (packageName in current) commit(current - packageName)
        }
    }

    private fun profiles(): Map<String, GameProfile> {
        cachedProfiles?.let { return it }
        val loaded = try {
            val document = file.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
            parse(document)
        } catch (error: FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            emptyMap()
        }
        cachedProfiles = loaded
        return loaded
    }

    private fun commit(profiles: Map<String, GameProfile>) {
        val records = JSONArray()
        profiles.values.forEach { records.put(it.toJson()) }
        val document = JSONObject()
            .put("version", FORMAT_VERSION)
            .put("profiles", records)
            .toString()

        val stream = file.startWrite()
        try {
            stream.write(document.toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
        cachedProfiles = profiles
    }

    private fun parse(document: String): Map<String, GameProfile> {
        val root = JSONObject(document)
        check(root.getInt("version") == FORMAT_VERSION) { "Unsupported profile file version." }
        val records = root.getJSONArray("profiles")
        return buildMap {
            repeat(records.length()) { index ->
                val profile = records.getJSONObject(index).toProfile()
                require(profile.packageName.isNotBlank() && profile.packageName !in this) {
                    "Invalid or duplicate app package in the profile file."
                }
                put(profile.packageName, profile)
            }
        }
    }

    private fun GameProfile.toJson() = JSONObject()
        .put("packageName", packageName)
        .put("appName", appName)
        .put("width", width)
        .put("height", height)
        .put("refreshRate", refreshRate)
        .put("cpuLevel", cpuLevel)
        .put("gpuLevel", gpuLevel)
        .put("foveationLevel", foveationLevel)

    private fun JSONObject.toProfile() = GameProfile(
        packageName = getString("packageName"),
        appName = getString("appName"),
        width = getInt("width"),
        height = getInt("height"),
        refreshRate = getInt("refreshRate"),
        cpuLevel = getInt("cpuLevel"),
        gpuLevel = getInt("gpuLevel"),
        foveationLevel = getInt("foveationLevel"),
    )

    companion object {
        private const val FORMAT_VERSION = 1

        @Volatile
        private var instance: ProfileRepository? = null

        fun getInstance(context: Context): ProfileRepository = instance ?: synchronized(this) {
            instance ?: ProfileRepository(context.applicationContext).also { instance = it }
        }
    }
}
