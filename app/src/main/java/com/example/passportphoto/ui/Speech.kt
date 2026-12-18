package com.example.passportphoto.ui

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.example.passportphoto.model.GuideSection
import com.example.passportphoto.model.PhotoSpec
import java.util.Locale

/** Thin wrapper around Android's built-in text-to-speech. Speaks nothing until the engine is ready. */
class Speaker(ctx: Context) : TextToSpeech.OnInitListener {
    private val tts = TextToSpeech(ctx.applicationContext, this)
    private var ready = false
    /** Id passed to the `say` that's still being spoken, or null. Observable from Compose. */
    var speaking by mutableStateOf<String?>(null)
        private set

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        if (ready) tts.language = Locale.getDefault()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (speaking == id) speaking = null }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { if (speaking == id) speaking = null }
        })
    }

    /** Speak `text`, cutting off anything still being spoken. */
    fun say(text: String, id: String = "say") {
        if (!ready) return
        speaking = id
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    fun stop() { tts.stop(); speaking = null }
    fun shutdown() { tts.stop(); tts.shutdown() }
}

/** A Speaker tied to the calling screen; shut down when the screen leaves. */
@Composable
fun rememberSpeaker(): Speaker {
    val ctx = LocalContext.current
    val speaker = remember { Speaker(ctx) }
    DisposableEffect(Unit) { onDispose { speaker.shutdown() } }
    return speaker
}

/** One guidelines section as spoken text: title, each card as "Do" / "Don't", then the notes. */
fun spokenSection(sec: GuideSection, spec: PhotoSpec): String = buildString {
    append(sec.title).append(". ")
    if (sec.showDiagram) append(if (spec.heightLabel == null) "The photo is ${spec.sizeLabel} square. " else "The photo is ${spec.sizeLabel} wide and ${spec.heightLabel} tall. ")
    sec.cards.forEach { append(if (it.good) "Do: " else "Don't: ").append(it.title).append(". ") }
    sec.notes.forEach { append(it).append(' ') }
}.replace("×", " by ").replace("–", " to ")
