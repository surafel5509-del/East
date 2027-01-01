package com.east.engine.model

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Project ZIP002 export/import (format "east-project-zip" v1).
 *
 * Layout:
 *   manifest.json       { format, version, engine, project, files:[{asset,file,kind}] }
 *   project.east.json   scene graph with asset *contents stripped* (names/kinds kept)
 *   assets/<file>       raw asset bytes (textures, scripts, meshes incl .glb/.bin)
 *
 * Keeping binary/text content out of the JSON makes the archive smaller and
 * the project file human-inspectable. Pure Kotlin + java.util.zip — the same
 * code runs in the editor, the player, and unit tests.
 */
object ProjectZip {

    const val FORMAT = "east-project-zip"
    const val VERSION = 1
    private const val PROJECT_ENTRY = "project.east.json"
    private const val MANIFEST_ENTRY = "manifest.json"
    private const val ASSETS_PREFIX = "assets/"

    private fun sanitize(name: String): String {
        val clean = name.replace('\\', '/').substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', '_', '-')
        return clean.ifEmpty { "asset" }
    }

    private fun uniqueEntryName(base: String, used: MutableSet<String>): String {
        var candidate = base
        var n = 1
        while (!used.add(candidate)) {
            val dot = base.lastIndexOf('.')
            candidate = if (dot > 0) base.substring(0, dot) + "_" + n + base.substring(dot) else base + "_" + n
            n++
        }
        return candidate
    }

    private fun decodeDataUrl(url: String): ByteArray? = try {
        Base64.getDecoder().decode(url.substringAfter(",", url))
    } catch (e: Exception) { null }

    private fun encodeDataUrl(mime: String, bytes: ByteArray): String =
        "data:$mime;base64," + Base64.getEncoder().encodeToString(bytes)

    /** Pack [project] (with all asset contents) into ZIP bytes. */
    fun export(project: Project): ByteArray {
        // Stripped copy for the JSON entry: same graph, asset contents removed.
        val stripped = Project.fromJson(project.toJson())
        stripped.assets.forEach { it.text = null; it.dataUrl = null }

        val used = HashSet<String>()
        val files = mutableListOf<Map<String, Any?>>()
        val assetBytes = LinkedHashMap<String, ByteArray>()
        for (a in project.assets) {
            val bytes = a.dataUrl?.let { decodeDataUrl(it) } ?: a.text?.toByteArray(Charsets.UTF_8) ?: continue
            val entry = ASSETS_PREFIX + uniqueEntryName(sanitize(a.name), used)
            assetBytes[entry] = bytes
            files.add(linkedMapOf("asset" to a.name, "file" to entry, "kind" to a.kind))
        }

        val manifest = linkedMapOf<String, Any?>(
            "format" to FORMAT,
            "version" to VERSION,
            "engine" to "EAST 0.5",
            "project" to stripped.name,
            "files" to files
        )

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            put(MANIFEST_ENTRY, Json.write(manifest).toByteArray(Charsets.UTF_8))
            put(PROJECT_ENTRY, stripped.toJson().toByteArray(Charsets.UTF_8))
            for ((name, bytes) in assetBytes) put(name, bytes)
        }
        return baos.toByteArray()
    }

    /**
     * Unpack ZIP [bytes] into a [Project] with asset contents restored.
     * Throws IllegalArgumentException with a readable message on bad input.
     * Returns the project plus a count of restored asset files.
     */
    class ImportResult(val project: Project, val restoredAssets: Int, val missingAssets: Int)

    fun import(bytes: ByteArray): ImportResult {
        val entries = LinkedHashMap<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    if (!e.isDirectory) {
                        val name = e.name.replace('\\', '/')
                        if (!name.contains("..")) {
                            val baos = ByteArrayOutputStream()
                            val buf = ByteArray(8192)
                            while (true) {
                                val n = zip.read(buf)
                                if (n < 0) break
                                baos.write(buf, 0, n)
                            }
                            entries[name] = baos.toByteArray()
                        }
                    }
                    e = zip.nextEntry
                }
            }
        } catch (ex: Exception) {
            throw IllegalArgumentException("Not a readable ZIP file (${ex.message})")
        }
        if (entries.isEmpty()) throw IllegalArgumentException("ZIP archive is empty")

        val projectBytes = entries[PROJECT_ENTRY]
            ?: entries.entries.firstOrNull { it.key.endsWith(".east.json") }?.value
            ?: throw IllegalArgumentException("ZIP contains no project.east.json entry")
        val project = try {
            Project.fromJson(String(projectBytes, Charsets.UTF_8))
        } catch (ex: Exception) {
            throw IllegalArgumentException("project.east.json is invalid (${ex.message})")
        }

        // Optional manifest gives asset-name → file mapping (handles duplicates).
        val manifestFiles = mutableMapOf<String, String>()
        entries[MANIFEST_ENTRY]?.let { mb ->
            try {
                val man = Json.parse(String(mb, Charsets.UTF_8)).asMap()
                for (fAny in man["files"].asList()) {
                    val f = fAny.asMap()
                    val asset = f["asset"].asString()
                    val file = f["file"].asString()
                    if (asset.isNotEmpty() && file.isNotEmpty()) manifestFiles[asset] = file
                }
            } catch (_: Exception) { /* manifest optional; fall back to name matching */ }
        }

        var restored = 0
        var missing = 0
        for (a in project.assets) {
            val entryName = manifestFiles[a.name] ?: ASSETS_PREFIX + sanitize(a.name)
            val fileBytes = entries[entryName]
            if (fileBytes == null) { missing++; continue }
            when (a.kind) {
                "texture" -> a.dataUrl = encodeDataUrl("image/*", fileBytes)
                "mesh" -> {
                    if (a.name.endsWith(".glb", true) || a.name.endsWith(".bin", true)) {
                        a.dataUrl = encodeDataUrl("application/octet-stream", fileBytes)
                    } else {
                        a.text = String(fileBytes, Charsets.UTF_8)
                    }
                }
                else -> a.text = String(fileBytes, Charsets.UTF_8)
            }
            restored++
        }
        return ImportResult(project, restored, missing)
    }
}
