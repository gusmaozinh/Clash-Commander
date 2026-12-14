package com.arenaai.clash

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.net.Uri
import android.provider.Settings
import android.graphics.Typeface
import android.view.Gravity
import android.widget.*
import android.graphics.Color
import com.arenaai.clash.capture.ScreenCaptureService

class MainActivity : Activity() {
    private val captureRequestCode = 4107
    private lateinit var captureStatus: TextView
    private lateinit var diagnostics: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 30, 24, 24)
            setBackgroundColor(Color.rgb(15, 22, 36))
        }
        fun label(text: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) =
            TextView(this).apply {
                this.text = text
                textSize = size
                setTextColor(color)
                if (bold) setTypeface(null, Typeface.BOLD)
                gravity = Gravity.START
            }

        root.addView(label("ARENA AI", 30f, Color.rgb(95, 190, 255), true))
        root.addView(label("Piloto automático para Clash Royale", 16f))
        root.addView(Space(this).apply { minimumHeight = 22 })

        root.addView(label("SEM CADASTRO MANUAL", 18f, Color.rgb(95, 220, 160), true))
        root.addView(label(
            "O objetivo é reconhecer seu baralho diretamente na partida. Você não precisa escrever as oito cartas.",
            15f, Color.WHITE
        ))
        root.addView(Space(this).apply { minimumHeight = 22 })

        root.addView(label("ETAPA ATUAL: RECONHECIMENTO DAS CARTAS", 17f, Color.WHITE, true))
        root.addView(label(
            "A captura testa OCR do elixir e o modelo local para reconhecer as quatro cartas da mão. O resultado das cartas ainda precisa ser validado no jogo; tropas e jogadas automáticas continuam pendentes.",
            14f, Color.rgb(210, 218, 230)
        ))
        root.addView(Space(this).apply { minimumHeight = 18 })

        captureStatus = label("Captura da tela: verificando…", 15f, Color.rgb(255, 205, 95), true)
        root.addView(captureStatus)

        root.addView(Button(this).apply {
            text = "ATIVAR JANELA FLUTUANTE"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    val permissionIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                    startActivity(permissionIntent)
                } else {
                    Toast.makeText(this@MainActivity, "Permissão liberada. Agora autorize a captura da tela.", Toast.LENGTH_LONG).show()
                }
            }
        })
        root.addView(Button(this).apply {
            text = "AUTORIZAR CAPTURA DA TELA"
            setOnClickListener {
                val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                @Suppress("DEPRECATION")
                startActivityForResult(manager.createScreenCaptureIntent(), captureRequestCode)
            }
        })
        root.addView(Button(this).apply {
            text = "ATIVAR / DESATIVAR PILOTO AUTOMÁTICO"
            setOnClickListener {
                val prefs = getSharedPreferences(ScreenCaptureService.PREFS, MODE_PRIVATE)
                val enabled = !prefs.getBoolean(ScreenCaptureService.KEY_AUTO_PLAY_ENABLED, false)
                prefs.edit().putBoolean(ScreenCaptureService.KEY_AUTO_PLAY_ENABLED, enabled)
                    .putString(ScreenCaptureService.KEY_AUTO_PLAY_STATUS, if (enabled) "Ativado; autorize o serviço de acessibilidade." else "Desativado.")
                    .apply()
                if (enabled) {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    Toast.makeText(this@MainActivity, "Ative Arena AI na Acessibilidade. Depois volte ao jogo.", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@MainActivity, "Piloto automático desativado.", Toast.LENGTH_SHORT).show()
                }
            }
        })
        root.addView(Button(this).apply {
            text = "PARAR CAPTURA"
            setOnClickListener {
                startService(Intent(this@MainActivity, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_STOP
                })
                refreshDiagnostics()
            }
        })
        root.addView(label(
            "IMPORTANTE: depois de autorizar a captura, saia desta tela e abra o Clash Royale. Deixe o jogo visível durante a partida. Se voltar para esta tela, o Arena AI vai analisar o próprio aplicativo, não o campo de batalha.",
            14f, Color.rgb(255, 205, 95), true
        ))

        root.addView(Space(this).apply { minimumHeight = 18 })
        root.addView(label("DIAGNÓSTICO DA TELA", 17f, Color.WHITE, true))
        diagnostics = label("Ainda não há quadros recebidos.", 14f, Color.rgb(210, 218, 230))
        root.addView(diagnostics)
        root.addView(Button(this).apply {
            text = "ATUALIZAR DIAGNÓSTICO"
            setOnClickListener { refreshDiagnostics() }
        })

        root.addView(Space(this).apply { minimumHeight = 18 })
        root.addView(label("PRÓXIMAS ETAPAS", 17f, Color.WHITE, true))
        root.addView(label("1. Validar captura e leitura dos quadros", 14f, Color.rgb(95, 220, 160)))
        root.addView(label("2. Testar reconhecimento automático das quatro cartas", 14f, Color.rgb(95, 220, 160)))
        root.addView(label("3. Reconhecer tropas e estado da arena", 14f, Color.LTGRAY))
        root.addView(label("4. Execução automática por acessibilidade (ativação opcional)", 14f, Color.LTGRAY))

        setContentView(ScrollView(this).apply { addView(root) })
        refreshDiagnostics()
    }

    private fun refreshDiagnostics() {
        val prefs = getSharedPreferences(ScreenCaptureService.PREFS, MODE_PRIVATE)
        val active = prefs.getBoolean(ScreenCaptureService.KEY_CAPTURE_ACTIVE, false)
        val captureError = prefs.getString(ScreenCaptureService.KEY_CAPTURE_ERROR, null)
        val frames = prefs.getLong(ScreenCaptureService.KEY_FRAME_COUNT, 0L)
        captureStatus.text = if (active) "Captura da tela: ATIVA" else "Captura da tela: desligada"
        captureStatus.setTextColor(if (active) Color.rgb(95, 220, 160) else Color.rgb(255, 205, 95))

        if (frames <= 0L) {
            diagnostics.text = if (!captureError.isNullOrBlank()) {
                "Falha na captura: " + captureError + "\n\nEsse erro ajuda a identificar por que o Arena AI está fechando."
            } else if (active) {
                "Captura ligada, aguardando o primeiro quadro. Toque em atualizar em alguns segundos."
            } else {
                "Nenhum quadro recebido nesta sessão. Autorize a captura para testar."
            }
            return
        }

        val width = prefs.getInt(ScreenCaptureService.KEY_FRAME_WIDTH, 0)
        val height = prefs.getInt(ScreenCaptureService.KEY_FRAME_HEIGHT, 0)
        val red = prefs.getInt(ScreenCaptureService.KEY_AVG_RED, 0)
        val green = prefs.getInt(ScreenCaptureService.KEY_AVG_GREEN, 0)
        val blue = prefs.getInt(ScreenCaptureService.KEY_AVG_BLUE, 0)
        val top = prefs.getInt(ScreenCaptureService.KEY_TOP_BRIGHTNESS, 0)
        val middle = prefs.getInt(ScreenCaptureService.KEY_MIDDLE_BRIGHTNESS, 0)
        val bottom = prefs.getInt(ScreenCaptureService.KEY_BOTTOM_BRIGHTNESS, 0)
        val samples = prefs.getInt(ScreenCaptureService.KEY_FRAME_SAMPLES, 0)
        val regions = (0 until 9).map { i -> prefs.getInt(ScreenCaptureService.KEY_REGION_BRIGHTNESS_PREFIX + i, 0) }
        val lastFrame = prefs.getLong(ScreenCaptureService.KEY_LAST_FRAME_AT, 0L)
        val hasElixirCandidate = prefs.getBoolean(ScreenCaptureService.KEY_ELIXIR_FOUND, false)
        val elixirCandidate = prefs.getInt(ScreenCaptureService.KEY_ELIXIR_CANDIDATE, -1)
        val elixirConfidence = prefs.getFloat(ScreenCaptureService.KEY_ELIXIR_CONFIDENCE, 0f)
        val handCards = prefs.getString(ScreenCaptureService.KEY_HAND_CARDS, "").orEmpty()
        val handModelReady = prefs.getBoolean(ScreenCaptureService.KEY_HAND_MODEL_READY, false)
        val ownElixir = prefs.getInt(ScreenCaptureService.KEY_OWN_ELIXIR, -1)
        val ownElixirConfidence = prefs.getFloat(ScreenCaptureService.KEY_OWN_ELIXIR_CONFIDENCE, 0f)
        val ownElixirAt = prefs.getLong(ScreenCaptureService.KEY_OWN_ELIXIR_AT, 0L)
        val ownElixirAge = if (ownElixirAt > 0L) ((System.currentTimeMillis() - ownElixirAt).coerceAtLeast(0L) / 1000L) else -1L
        val ownElixirText = if (ownElixir in 0..10 && ownElixirAge <= 3L) "$ownElixir/10 (confiança ${(ownElixirConfidence * 100).toInt()}%, há ${ownElixirAge}s)" else "indisponível ou leitura antiga"
        val unitDetectorStatus = prefs.getString(ScreenCaptureService.KEY_UNIT_DETECTOR_STATUS, "Detector de tropas ainda não executado.").orEmpty()
        val moveSuggestion = prefs.getString(ScreenCaptureService.KEY_MOVE_SUGGESTION, "Ainda sem sugestão tática.").orEmpty()
        val autoStatus = prefs.getString(ScreenCaptureService.KEY_AUTO_PLAY_STATUS, "Piloto automático desligado.").orEmpty()
        val autoStatus = prefs.getString(ScreenCaptureService.KEY_AUTO_PLAY_STATUS, "Piloto automático desligado.").orEmpty()
        val opponentActivity = prefs.getString(ScreenCaptureService.KEY_OPPONENT_ACTIVITY, "Nenhuma atividade visual detectada ainda.").orEmpty()
        val matchRemaining = prefs.getInt(ScreenCaptureService.KEY_MATCH_REMAINING_SECONDS, -1)
        val matchOcrText = prefs.getString(ScreenCaptureService.KEY_MATCH_OCR_TEXT, "").orEmpty()
        val matchElapsed = prefs.getInt(ScreenCaptureService.KEY_MATCH_ELAPSED_SECONDS, -1)
        val matchClockConfidence = prefs.getFloat(ScreenCaptureService.KEY_MATCH_CLOCK_CONFIDENCE, 0f)
        val matchClockAt = prefs.getLong(ScreenCaptureService.KEY_MATCH_CLOCK_AT, 0L)
        val matchClockAge = if (matchClockAt > 0L) ((System.currentTimeMillis() - matchClockAt).coerceAtLeast(0L) / 1000L) else -1L
        val enemyElixir = prefs.getFloat(ScreenCaptureService.KEY_ENEMY_ELIXIR_ESTIMATE, -1f)
        val enemyElixirConfidence = prefs.getFloat(ScreenCaptureService.KEY_ENEMY_ELIXIR_CONFIDENCE, 0f)
        val enemyPlaysObserved = prefs.getInt(ScreenCaptureService.KEY_ENEMY_PLAYS_OBSERVED, 0)
        val enemyElixirAt = prefs.getLong(ScreenCaptureService.KEY_ENEMY_ELIXIR_AT, 0L)
        val enemyElixirAge = if (enemyElixirAt > 0L) ((System.currentTimeMillis() - enemyElixirAt).coerceAtLeast(0L) / 1000L) else -1L
        val enemyElixirText = if (enemyElixir >= 0f && enemyElixirAge <= 8L) {
            "${String.format(java.util.Locale.US, "%.1f", enemyElixir.coerceIn(0f, 10f))}/10 (parcial: não desconta cartas do adversário; $enemyPlaysObserved identificadas; atualização há ${enemyElixirAge}s)"
        } else "indisponível: aguardando leitura confiável do relógio"
        val matchClockText = if (matchRemaining >= 0) {
            val secondsText = (matchRemaining % 60).toString().padStart(2, '0')
            "${matchRemaining / 60}:$secondsText (decorrido ${matchElapsed}s, confiança ${(matchClockConfidence * 100).toInt()}%, há ${matchClockAge}s)"
        } else "não identificado"
        val ageSeconds = if (lastFrame > 0L) ((System.currentTimeMillis() - lastFrame).coerceAtLeast(0L) / 1000L) else -1L

        diagnostics.text = "Quadros recebidos: $frames\n" +
            "Resolução: ${width} × ${height}\n" +
            "Média RGB: $red, $green, $blue\n" +
            "Brilho (alto / meio / baixo): $top / $middle / $bottom\n" +
            "Amostras analisadas: $samples\n" +
            "Brilho por região (3 × 3, de cima para baixo):\n" +
            "${regions.take(3).joinToString("  ")}\n" +
            "${regions.subList(3, 6).joinToString("  ")}\n" +
            "${regions.takeLast(3).joinToString("  ")}\n" +
            "Último quadro há: ${ageSeconds}s\n\n" +
            "OCR (candidato de elixir): ${if (hasElixirCandidate) "$elixirCandidate (confiança ${(elixirConfidence * 100).toInt()}%)" else "não identificado"}\n" +
            "Cartas reconhecidas (modelo local): ${if (handCards.isBlank()) "não identificadas" else handCards}\n" +
            "Modelo das cartas da sua mão: ${if (handModelReady) "carregado" else "indisponível"}\n" +
            "Seu elixir (OCR): $ownElixirText\n" +
            "Detector de tropas do adversário: $unitDetectorStatus\n" +
            "Análise tática: $moveSuggestion\n" +
            "Piloto automático: $autoStatus\\n" +
            "Relógio da partida: $matchClockText\n" +
            "Texto lido pelo OCR: ${if (matchOcrText.isBlank()) "nenhum texto" else matchOcrText}\n" +
            "Elixir estimado do adversário: $enemyElixirText\n" +
            "Adversário: $opponentActivity\n" +
            "O aviso detecta mudança visual, não identifica a carta.\n" +
            "A identificação é experimental e precisa ser validada em partidas reais. Tropas e jogadas automáticas ainda estão pendentes."
    }

    override fun onResume() {
        super.onResume()
        if (::diagnostics.isInitialized) refreshDiagnostics()
    }

    @Deprecated("Deprecated in Android, retained for compatibility with the screen-capture result flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == captureRequestCode) {
            if (resultCode == RESULT_OK && data != null) {
                val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                    putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
                }
                if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent)
                else startService(serviceIntent)
                Toast.makeText(this, "Autorização recebida. Atualize o diagnóstico em alguns segundos.", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "Captura não autorizada.", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
