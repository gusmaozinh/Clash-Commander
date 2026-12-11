package com.arenaai.clash

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.graphics.Typeface
import android.view.Gravity
import android.widget.*
import android.graphics.Color
import com.arenaai.clash.capture.ScreenCaptureService

class MainActivity : Activity() {
    private val captureRequestCode = 4107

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
            "O Arena AI foi pensado para reconhecer seu baralho diretamente na partida. Você não precisa escrever as oito cartas.",
            15f, Color.WHITE
        ))
        root.addView(Space(this).apply { minimumHeight = 22 })

        root.addView(label("ETAPA ATUAL: VISÃO DA TELA", 17f, Color.WHITE, true))
        root.addView(label(
            "Esta etapa pede autorização do Android para receber imagens da tela. A captura ainda não reconhece cartas nem joga; ela prepara a entrada visual para o detector.",
            14f, Color.rgb(210, 218, 230)
        ))
        root.addView(Space(this).apply { minimumHeight = 18 })

        val status = label("Captura da tela: desligada", 15f, Color.rgb(255, 205, 95), true)
        root.addView(status)

        val start = Button(this).apply {
            text = "AUTORIZAR CAPTURA DA TELA"
            setOnClickListener {
                val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                @Suppress("DEPRECATION")
                startActivityForResult(manager.createScreenCaptureIntent(), captureRequestCode)
            }
        }
        root.addView(start)

        val stop = Button(this).apply {
            text = "PARAR CAPTURA"
            setOnClickListener {
                startService(Intent(this@MainActivity, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_STOP
                })
                status.text = "Captura da tela: desligada"
                status.setTextColor(Color.rgb(255, 205, 95))
            }
        }
        root.addView(stop)

        root.addView(Space(this).apply { minimumHeight = 18 })
        root.addView(label("PRÓXIMAS ETAPAS", 17f, Color.WHITE, true))
        root.addView(label("1. Captura autorizada da tela: nesta etapa", 14f, Color.rgb(95, 220, 160)))
        root.addView(label("2. Reconhecer cartas, tropas e elixir: pendente", 14f, Color.LTGRAY))
        root.addView(label("3. Decidir e controlar jogadas: pendente", 14f, Color.LTGRAY))

        setContentView(root)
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
                Toast.makeText(this, "Autorização recebida. A captura foi iniciada.", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "Captura não autorizada.", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
