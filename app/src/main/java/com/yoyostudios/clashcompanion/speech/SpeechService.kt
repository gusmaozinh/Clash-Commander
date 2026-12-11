package com.yoyostudios.clashcompanion.speech

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

class SpeechService : Service() {

    companion object {
        private const val TAG = "ClashCompanion"
        private const val CHANNEL_ID = "clash_companion_speech"
        private const val NOTIFICATION_ID = 1002

        var instance: SpeechService? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null

    @Volatile
    private var isListening = false

    @Volatile
    private var ready = false

    var onTranscript: ((text: String, latencyMs: Long) -> Unit)? = null

    fun isReady(): Boolean = ready

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        Log.i(TAG, "STT: Serviço de voz criado")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        initializeRecognizer()
        return START_NOT_STICKY
    }

    private fun initializeRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            ready = false
            Log.e(TAG, "STT: Nenhum serviço de reconhecimento de voz disponível")
            onTranscript?.invoke("[ERRO: serviço de voz indisponível]", 0)
            return
        }

        try {
            recognizer?.destroy()
            recognizer = SpeechRecognizer.createSpeechRecognizer(applicationContext)
            recognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: android.os.Bundle?) {
                    Log.i(TAG, "STT: Pronto para ouvir em português")
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    Log.w(TAG, "STT: Erro no reconhecimento: $error")
                    if (isListening) {
                        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ||
                            error == SpeechRecognizer.ERROR_CLIENT) {
                            isListening = false
                            onTranscript?.invoke("[ERRO: verifique a permissão do microfone]", 0)
                        } else {
                            handler.postDelayed({ startRecognitionCycle() }, 700)
                        }
                    }
                }

                override fun onResults(results: android.os.Bundle?) {
                    val startedAt = recognitionStartedAt
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val transcript = matches?.firstOrNull()?.trim().orEmpty()
                    if (transcript.isNotBlank()) {
                        val elapsed = System.currentTimeMillis() - startedAt
                        Log.i(TAG, "STT: Texto reconhecido: '$transcript' (${elapsed}ms)")
                        onTranscript?.invoke(transcript, elapsed)
                    }
                    if (isListening) handler.postDelayed({ startRecognitionCycle() }, 250)
                }

                override fun onPartialResults(partialResults: android.os.Bundle?) {}
                override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
            })
            ready = recognizer != null
            Log.i(TAG, "STT: Reconhecimento de voz pt-BR inicializado")
        } catch (e: Exception) {
            ready = false
            Log.e(TAG, "STT: Falha ao iniciar reconhecimento: ${e.message}", e)
            onTranscript?.invoke("[ERRO: não foi possível iniciar a voz]", 0)
        }
    }

    private var recognitionStartedAt: Long = 0L

    private fun startRecognitionCycle() {
        if (!isListening || recognizer == null) return
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            recognitionStartedAt = System.currentTimeMillis()
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "STT: Não foi possível iniciar a escuta: ${e.message}", e)
            if (isListening) handler.postDelayed({ startRecognitionCycle() }, 1000)
        }
    }

    fun startListening() {
        if (isListening) return
        if (!ready || recognizer == null) {
            onTranscript?.invoke("[ERRO: reconhecimento de voz ainda não está pronto]", 0)
            return
        }
        isListening = true
        startRecognitionCycle()
        Log.i(TAG, "STT: Escuta iniciada")
    }

    fun stopListening() {
        isListening = false
        handler.removeCallbacksAndMessages(null)
        try {
            recognizer?.cancel()
        } catch (e: Exception) {
            Log.w(TAG, "STT: Erro ao interromper escuta: ${e.message}")
        }
        Log.i(TAG, "STT: Escuta interrompida")
    }

    fun reloadHotwords() {
        Log.i(TAG, "STT: Reconhecimento Android em português; sem recarga de modelo")
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Reconhecimento de voz",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Reconhecimento de comandos de voz do Clash Commander"
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Clash Commander")
            .setContentText("Reconhecimento de voz ativo")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopListening()
        recognizer?.destroy()
        recognizer = null
        ready = false
        instance = null
        super.onDestroy()
        Log.i(TAG, "STT: Serviço de voz encerrado")
    }
}
