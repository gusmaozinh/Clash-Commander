package com.arenaai.clash

import android.app.Activity
import android.os.Bundle
import android.graphics.Typeface
import android.view.Gravity
import android.widget.*
import android.graphics.Color

class MainActivity : Activity() {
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
        root.addView(Space(this).apply { minimumHeight = 28 })

        root.addView(label("SEM CADASTRO MANUAL", 18f, Color.rgb(95, 220, 160), true))
        root.addView(label(
            "O objetivo é identificar seu baralho diretamente na partida. Você não deve precisar escrever os nomes das oito cartas.",
            15f, Color.WHITE
        ))
        root.addView(Space(this).apply { minimumHeight = 22 })

        root.addView(label("ETAPAS DO DESENVOLVIMENTO", 17f, Color.WHITE, true))
        root.addView(label("1. Estrutura do aplicativo: concluída", 15f, Color.rgb(95, 220, 160)))
        root.addView(label("2. Primeira lógica estratégica: iniciada", 15f, Color.rgb(255, 205, 95)))
        root.addView(label("3. Capturar e reconhecer a arena: pendente", 15f, Color.LTGRAY))
        root.addView(label("4. Controlar as jogadas automaticamente: pendente", 15f, Color.LTGRAY))

        root.addView(Space(this).apply { minimumHeight = 24 })
        val note = label(
            "Esta versão ainda NÃO joga partidas. Não precisa instalar nem configurar nada agora. A próxima etapa é implementar a captura visual autorizada pelo Android e testar o reconhecimento automático.",
            14f, Color.rgb(210, 218, 230)
        )
        note.setPadding(14, 14, 14, 14)
        note.setBackgroundColor(Color.rgb(30, 42, 60))
        root.addView(note)
        setContentView(root)
    }
}
