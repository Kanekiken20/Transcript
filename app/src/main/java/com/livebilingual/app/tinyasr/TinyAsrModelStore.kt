package com.livebilingual.app.tinyasr

import android.content.Context
import com.livebilingual.app.model.TinyAsrLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream

/**
 * Unpacks the bundled TinyASR v11 + TinyLID models into app-private storage on demand.
 *
 * Only the models needed for the selected language mode are unpacked, keeping
 * disk use and first-start latency low. A version marker cleans up legacy v10
 * packs and supports self-healing re-unpacking if a file is ever corrupted.
 */
class TinyAsrModelStore(private val context: Context) {

    data class PreparedFiles(
        val englishModel: File?,
        val arabicModel: File?,
        val vad: File,
        val lid: File?
    )

    suspend fun ensureReady(language: TinyAsrLanguage): PreparedFiles = withContext(Dispatchers.IO) {
        unpackMutex.withLock {
            val dir = File(context.filesDir, MODEL_DIRECTORY).apply { mkdirs() }
            migrateLegacyPacksIfNeeded(dir)

            val vad = installGzipIfNeeded(dir, VAD_ASSET, VAD_FILE)
            val english = when (language) {
                TinyAsrLanguage.AUTO, TinyAsrLanguage.ENGLISH ->
                    installGzipIfNeeded(dir, ENGLISH_ASSET, ENGLISH_FILE)
                TinyAsrLanguage.ARABIC_EGYPTIAN, TinyAsrLanguage.ARABIC -> null
            }
            val arabic = when (language) {
                TinyAsrLanguage.AUTO, TinyAsrLanguage.ARABIC_EGYPTIAN, TinyAsrLanguage.ARABIC ->
                    installGzipIfNeeded(dir, ARABIC_ASSET, ARABIC_FILE)
                TinyAsrLanguage.ENGLISH -> null
            }
            val lid = if (language == TinyAsrLanguage.AUTO) {
                installGzipIfNeeded(dir, LID_ASSET, LID_FILE)
            } else {
                null
            }
            PreparedFiles(englishModel = english, arabicModel = arabic, vad = vad, lid = lid)
        }
    }

    suspend fun reinstallFile(fileName: String): File = withContext(Dispatchers.IO) {
        unpackMutex.withLock {
            val dir = File(context.filesDir, MODEL_DIRECTORY).apply { mkdirs() }
            val asset = when (fileName) {
                ENGLISH_FILE -> ENGLISH_ASSET
                ARABIC_FILE -> ARABIC_ASSET
                VAD_FILE -> VAD_ASSET
                LID_FILE -> LID_ASSET
                else -> throw IllegalArgumentException("Unknown TinyASR file: $fileName")
            }
            File(dir, fileName).delete()
            installGzipIfNeeded(dir, asset, fileName)
        }
    }

    fun isReady(language: TinyAsrLanguage): Boolean {
        val dir = File(context.filesDir, MODEL_DIRECTORY)
        val required = when (language) {
            TinyAsrLanguage.AUTO -> listOf(ENGLISH_FILE, ARABIC_FILE, VAD_FILE, LID_FILE)
            TinyAsrLanguage.ENGLISH -> listOf(ENGLISH_FILE, VAD_FILE)
            TinyAsrLanguage.ARABIC_EGYPTIAN, TinyAsrLanguage.ARABIC -> listOf(ARABIC_FILE, VAD_FILE)
        }
        return required.all { isNonEmptyFile(File(dir, it)) }
    }

    private fun migrateLegacyPacksIfNeeded(dir: File) {
        val marker = File(dir, MANIFEST_MARKER)
        val currentStamp = runCatching { marker.readText(Charsets.UTF_8).trim() }.getOrNull()
        if (currentStamp == PACK_SCHEMA_VERSION) return

        // Remove superseded v10 pack if present from an earlier build
        File(dir, LEGACY_ENGLISH_FILE).delete()
        File(dir, "$LEGACY_ENGLISH_FILE.part").delete()
        runCatching { marker.writeText(PACK_SCHEMA_VERSION, Charsets.UTF_8) }
    }

    private fun isNonEmptyFile(file: File): Boolean = file.isFile && file.length() > 0L

    private fun installGzipIfNeeded(dir: File, assetName: String, fileName: String): File {
        val target = File(dir, fileName)
        if (isNonEmptyFile(target)) return target

        val temporary = File(dir, "$fileName.part")
        temporary.delete()
        try {
            context.assets.open(assetName).use { input ->
                GZIPInputStream(input, COPY_BUFFER_SIZE).use { gzip ->
                    FileOutputStream(temporary).use { output ->
                        val buffer = ByteArray(COPY_BUFFER_SIZE)
                        while (true) {
                            val count = gzip.read(buffer)
                            if (count <= 0) break
                            output.write(buffer, 0, count)
                        }
                        output.flush()
                        runCatching { output.fd.sync() }
                    }
                }
            }
            if (!isNonEmptyFile(temporary)) {
                throw IllegalStateException("Unpacked TinyASR model $fileName was empty.")
            }
            if (target.exists()) target.delete()
            if (!temporary.renameTo(target)) {
                throw IllegalStateException("Could not finalize TinyASR model $fileName.")
            }
            return target
        } catch (t: Throwable) {
            temporary.delete()
            throw t
        }
    }

    companion object {
        const val MODEL_DIRECTORY = "tinyasr"
        const val ENGLISH_FILE = "en.tzf"
        const val ARABIC_FILE = "ar.tzf"
        const val VAD_FILE = "silero_vad.onnx"
        const val LID_FILE = "tinylid.bin"

        private const val LEGACY_ENGLISH_FILE = "en-ru-uk.tzf"
        private const val MANIFEST_MARKER = "pack_schema.txt"
        private const val PACK_SCHEMA_VERSION = "tinyasr_v11_en_ar_lid"

        private const val ENGLISH_ASSET = "tinyasr/en.tzf.gzip"
        private const val ARABIC_ASSET = "tinyasr/ar.tzf.gzip"
        private const val VAD_ASSET = "tinyasr/silero_vad.onnx.gzip"
        private const val LID_ASSET = "tinyasr/tinylid.bin.gzip"
        private const val COPY_BUFFER_SIZE = 64 * 1024

        private val unpackMutex = Mutex()
    }
}
