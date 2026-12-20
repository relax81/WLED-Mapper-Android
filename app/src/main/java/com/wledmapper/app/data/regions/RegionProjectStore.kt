package com.wledmapper.app.data.regions

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.wledmapper.app.domain.regions.RegionProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

data class ProjectSummary(val id: String, val name: String, val modifiedAt: Long)

/**
 * Stores region projects in the app's private storage: one folder per project with project.json and
 * photo.jpg. Also keeps the photo of the last scan, from which new projects are created.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RegionProjectStore(context: Context) {

    private val root = File(context.applicationContext.filesDir, "projects")
    private val scanPhoto = File(context.applicationContext.filesDir, "scan_photo.jpg")
    private val json = Json { ignoreUnknownKeys = true }

    /** One thread for everything, so that writes happen in the order they were requested. */
    private val io = Dispatchers.IO.limitedParallelism(1)

    suspend fun list(): List<ProjectSummary> = withContext(io) {
        root.listFiles().orEmpty()
            .mapNotNull { read(it.name) }
            .sortedByDescending { it.modifiedAt }
            .map { ProjectSummary(it.id, it.name, it.modifiedAt) }
    }

    suspend fun load(id: String): RegionProject? = withContext(io) { read(id) }

    suspend fun loadPhoto(id: String): Bitmap? = withContext(io) {
        File(folder(id), PHOTO).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
    }

    suspend fun save(project: RegionProject): Boolean = withContext(io) {
        runCatching {
            val folder = folder(project.id).apply { mkdirs() }
            val tmp = File(folder, "$PROJECT.tmp")
            tmp.writeText(json.encodeToString(RegionProject.serializer(), project))
            tmp.renameTo(File(folder, PROJECT))
        }.getOrDefault(false)
    }

    /** Copies the photo of the last scan into the project. false = there is none. */
    suspend fun useScanPhoto(id: String): Boolean = withContext(io) {
        if (!scanPhoto.exists()) return@withContext false
        runCatching {
            scanPhoto.copyTo(File(folder(id).apply { mkdirs() }, PHOTO), overwrite = true)
        }.isSuccess
    }

    suspend fun delete(id: String) {
        withContext(io) { folder(id).deleteRecursively() }
    }

    suspend fun saveScanPhoto(bitmap: Bitmap): Boolean = withContext(io) {
        runCatching {
            val tmp = File(scanPhoto.path + ".tmp")
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            tmp.renameTo(scanPhoto)
        }.getOrDefault(false)
    }

    suspend fun deleteScanPhoto() {
        withContext(io) { scanPhoto.delete() }
    }

    private fun folder(id: String) = File(root, id)

    private fun read(id: String): RegionProject? = runCatching {
        json.decodeFromString(RegionProject.serializer(), File(folder(id), PROJECT).readText())
    }.getOrNull()?.takeIf {
        it.id == id && it.points.size == it.ledCount && it.assignment.size == it.ledCount
    }

    private companion object {
        const val PROJECT = "project.json"
        const val PHOTO = "photo.jpg"
    }
}
