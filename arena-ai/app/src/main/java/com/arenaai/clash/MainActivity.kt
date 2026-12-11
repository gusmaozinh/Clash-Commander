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
            setPadding(24, 28, 24, 24)
            setBackgroundColor(Color.rgb(15, 22, 36))
        }
        fun label(text: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) =
            TextView(this).apply {
                this.text = text; textSize = size; setTextColor(color)
                if (bold) setTypeface(null, Typeface.BOLD)
            }
        root.addView(label("ARENA AI", 28f, Color.rgb(95, 190, 255), true))
        root.addView(label("Inteligência local para Clash Royale", 15f))
        root.addView(Space(this).apply { minimumHeight = 24 })
        root.addView(label("Seu baralho (8 cartas)", 19f, Color.WHITE, true))
        val deck = EditText(this).apply {
            hint = "Digite 8 cartas, uma por linha"
            setHintTextColor(Color.LTGRAY); setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(30, 42, 60))
            minLines = 8; gravity = Gravity.TOP; textSize = 16f
            setPadding(14, 14, 14, 14)
        }
        root.addView(deck, LinearLayout.LayoutParams(-1, 0, 1f))
        val status = label("Base inicial instalada. Reconhecimento da partida ainda será desenvolvido.", 14f, Color.LTGRAY)
        status.setPadding(0, 18, 0, 12)
        root.addView(status)
        val button = Button(this).apply {
            text = "SALVAR MEU BARALHO"
            setOnClickListener {
                val cards = deck.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                if (cards.size != 8) {
                    status.text = "Informe exatamente 8 cartas. Você colocou ${cards.size}."
                } else {
                    getSharedPreferences("arena", MODE_PRIVATE).edit()
                        .putString("deck", cards.joinToString("\n")).apply()
                    status.text = "Baralho salvo neste celular. Próxima etapa: visão da arena e decisões."
                }
            }
        }
        root.addView(button)
        setContentView(root)
        deck.setText(getSharedPreferences("arena", MODE_PRIVATE).getString("deck", "") ?: "")
    }
}
