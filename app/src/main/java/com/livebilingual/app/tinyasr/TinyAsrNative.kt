package com.livebilingual.app.tinyasr

/**
 * Abstraction over TinyASR + TinyLID native calls so the live adapter and
 * bilingual language controller are fully unit-testable on the JVM.
 */
interface TinyAsrBackend {
    fun version(): Int
    fun pinBigCores(): Int
    fun load(modelPath: String, vadPath: String, threads: Int): Long
    fun modelLanguages(model: Long): String
    fun freeModel(model: Long)
    fun sessionNew(model: Long, language: String, beam: Int, lowCpu: Boolean): Long
    fun sessionPush(session: Long, pcm: FloatArray, count: Int): String?
    fun sessionFinish(session: Long): String?
    fun sessionFree(session: Long)
    fun lidLoad(lidPath: String, vadPath: String, threads: Int): Long
    fun lidDetect(lid: Long, pcm: FloatArray, count: Int, candidates: String): String?
    fun lidFree(lid: Long)
}

/** Thin JNI surface for the pinned TinyASR v11 + TinyLID C API. */
internal object TinyAsrNative {
    @Volatile
    private var loaded = false

    private fun ensureLibraryLoaded() {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    System.loadLibrary("tinyasr_jni")
                    loaded = true
                }
            }
        }
    }

    fun backend(): TinyAsrBackend {
        ensureLibraryLoaded()
        return JniBackend
    }

    @JvmStatic external fun version(): Int
    @JvmStatic external fun pinBigCores(): Int
    @JvmStatic external fun load(modelPath: String, vadPath: String, threads: Int): Long
    @JvmStatic external fun modelLanguages(model: Long): String
    @JvmStatic external fun freeModel(model: Long)
    @JvmStatic external fun sessionNew(model: Long, language: String, beam: Int, lowCpu: Boolean): Long
    @JvmStatic external fun sessionPush(session: Long, pcm: FloatArray, count: Int): String?
    @JvmStatic external fun sessionFinish(session: Long): String?
    @JvmStatic external fun sessionFree(session: Long)
    @JvmStatic external fun lidLoad(lidPath: String, vadPath: String, threads: Int): Long
    @JvmStatic external fun lidDetect(lid: Long, pcm: FloatArray, count: Int, candidates: String): String?
    @JvmStatic external fun lidFree(lid: Long)

    private object JniBackend : TinyAsrBackend {
        override fun version(): Int = TinyAsrNative.version()
        override fun pinBigCores(): Int = TinyAsrNative.pinBigCores()
        override fun load(modelPath: String, vadPath: String, threads: Int): Long =
            TinyAsrNative.load(modelPath, vadPath, threads)
        override fun modelLanguages(model: Long): String = TinyAsrNative.modelLanguages(model)
        override fun freeModel(model: Long) = TinyAsrNative.freeModel(model)
        override fun sessionNew(model: Long, language: String, beam: Int, lowCpu: Boolean): Long =
            TinyAsrNative.sessionNew(model, language, beam, lowCpu)
        override fun sessionPush(session: Long, pcm: FloatArray, count: Int): String? =
            TinyAsrNative.sessionPush(session, pcm, count)
        override fun sessionFinish(session: Long): String? = TinyAsrNative.sessionFinish(session)
        override fun sessionFree(session: Long) = TinyAsrNative.sessionFree(session)
        override fun lidLoad(lidPath: String, vadPath: String, threads: Int): Long =
            TinyAsrNative.lidLoad(lidPath, vadPath, threads)
        override fun lidDetect(lid: Long, pcm: FloatArray, count: Int, candidates: String): String? =
            TinyAsrNative.lidDetect(lid, pcm, count, candidates)
        override fun lidFree(lid: Long) = TinyAsrNative.lidFree(lid)
    }
}
