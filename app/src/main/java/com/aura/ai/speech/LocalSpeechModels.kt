package com.aura.ai.speech

import android.content.Context
import com.aura.ai.agent.SpeechLanguage
import java.io.File

/**
 * On-device speech models. Files live in the app's external files folder, so they can be
 * installed with adb without storage permission:
 *   Android/data/com.aura.ai/files/speech-models/<folder>/
 *
 * Telugu-English (AI4Bharat IndicConformer, int8, MIT): Telugu and mixed Telugu-English.
 * English (India) (streaming zipformer, int8, Apache-2.0): Indian English.
 * Other languages have no offline model here and are not replaced by another language.
 */
enum class LocalModel(
    val folder: String,
    val title: String,
    val sizeText: String,
    val license: String,
    val source: String,
    val files: List<String>,
) {
    TELUGU_ENGLISH(
        folder = "te-en",
        title = "Telugu-English",
        sizeText = "138 MB",
        license = "MIT (AI4Bharat IndicConformer Telugu, sherpa-onnx int8)",
        source = "huggingface.co/csndhanasekar/sherpa-onnx-indicconformer-te-int8",
        files = listOf("tokens.txt", "model.int8.onnx"),
    ),
    ENGLISH_INDIA(
        folder = "en-in",
        title = "English (India)",
        sizeText = "70 MB",
        license = "Apache-2.0 (streaming zipformer Indian English, int8)",
        source = "huggingface.co/Akshatkasera007/STT-streaming-zipformer-indian-en",
        files = listOf("tokens.txt", "encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx"),
    ),
}

object LocalSpeechModels {
    private const val ROOT = "speech-models"

    /**
     * The on-device model for a "Speech language" setting, or null when this phone has no
     * offline model for it. "auto" uses the Telugu-English model because it hears both
     * languages, including mixed sentences.
     */
    fun modelFor(language: String): LocalModel? = when (language) {
        SpeechLanguage.AUTO, SpeechLanguage.TELUGU -> LocalModel.TELUGU_ENGLISH
        SpeechLanguage.ENGLISH_INDIA -> LocalModel.ENGLISH_INDIA
        else -> null
    }

    /** Model folders to check: app external files first (easy adb install), then internal files. */
    private fun roots(context: Context): List<File> {
        val out = ArrayList<File>(2)
        context.getExternalFilesDir(null)?.let { out.add(File(it, ROOT)) }
        out.add(File(context.filesDir, ROOT))
        return out
    }

    private fun complete(dir: File, model: LocalModel): Boolean =
        model.files.all { File(dir, it).let { f -> f.isFile && f.length() > 0L } }

    /** The folder that holds [model]; when it is missing, the preferred install folder. */
    fun dir(context: Context, model: LocalModel): File {
        val dirs = roots(context).map { File(it, model.folder) }
        return dirs.firstOrNull { complete(it, model) } ?: File(roots(context).last(), model.folder)
    }

    fun isInstalled(context: Context, model: LocalModel): Boolean =
        roots(context).any { complete(File(it, model.folder), model) }

    fun missingFiles(context: Context, model: LocalModel): List<String> {
        val dir = dir(context, model)
        return model.files.filter { File(dir, it).let { f -> !f.isFile || f.length() == 0L } }
    }
}
