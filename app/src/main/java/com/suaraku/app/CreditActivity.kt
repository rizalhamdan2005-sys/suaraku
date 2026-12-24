package com.suaraku.app

import android.app.Activity
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Layar credit: pembuat, fitur, teknologi, dan domain yang dipakai. */
class CreditActivity : Activity() {

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#3B1670")
        window.navigationBarColor = Color.parseColor("#07060D")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(24))
        }

        val logo = text("🎙️", 42f, "#FFFFFF").apply {
            background = box("#4B2A85", "#E6C068", 3, 50)
        }
        root.addView(logo, LinearLayout.LayoutParams(dp(96), dp(96)).apply { gravity = Gravity.CENTER_HORIZONTAL })

        val title = text("VOICE GLOBAL", 32f, "#FFE9A3")
        title.setTypeface(Typeface.SERIF, Typeface.BOLD)
        title.paint.shader = LinearGradient(
            0f, 0f, dp(320).toFloat(), 0f,
            intArrayOf(Color.parseColor("#B8862B"), Color.parseColor("#FFF1B8"), Color.parseColor("#B8862B")),
            null, Shader.TileMode.CLAMP
        )
        root.addView(title, wide(14))
        root.addView(text("Satu room, satu squad, satu suara", 13f, "#BFB3D9"), wide(4))

        val founder = card("#E6C068")
        founder.addView(text("👑", 28f, "#FFFFFF"))
        founder.addView(heading("FOUNDER & DEVELOPER", "#00E5FF"))
        founder.addView(bold("Muhammad Rizal Hamdan", 21f), wide(6))
        root.addView(founder, wide(20))

        val partner = card("#ED93B1")
        partner.addView(text("💖", 28f, "#FFFFFF"))
        partner.addView(heading("REKAN SEHIDUP SEMATI", "#ED93B1"))
        partner.addView(bold("Dinar", 21f), wide(6))
        root.addView(partner, wide(14))

        val features = card("#00E5FF")
        features.addView(heading("FITUR UNGGULAN", "#00E5FF"))
        for (item in listOf(
            "🎧  Voice room 5 orang",
            "📹  Video call grup",
            "💬  Chat, foto, pesan suara",
            "🎮  Tetap aktif saat main game",
            "🟢  Status online di grup"
        )) {
            features.addView(text(item, 14f, "#FFFFFF").apply { gravity = Gravity.START }, wide(8))
        }
        root.addView(features, wide(14))

        val tech = card("#7B45B8")
        tech.addView(heading("DIBANGUN DENGAN", "#00E5FF"))
        tech.addView(text("Kotlin · WebRTC · Node.js", 14f, "#FFFFFF"), wide(6))
        root.addView(tech, wide(14))

        // Hanya nama domain: tanpa email, username, atau password.
        val domains = card("#00E5FF")
        domains.addView(heading("CREDIT DOMAIN", "#FFE9A3"))
        for (domain in listOf("suaraku-beta.vercel.app", "github.com", "metered.ca", "google.com")) {
            domains.addView(text(domain, 14f, "#FFFFFF"), wide(8))
        }
        root.addView(domains, wide(14))

        @Suppress("DEPRECATION")
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        root.addView(text("Versi $version · © 2026 Muhammad Rizal Hamdan", 12f, "#FFE9A3"), wide(18))

        val back = Button(this).apply {
            text = "‹  Kembali"
            isAllCaps = false
            textSize = 16f
            setTextColor(Color.WHITE)
            background = box("#4B2A85", "#7B45B8", 1, 26)
            setOnClickListener { finish() }
        }
        root.addView(back, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(18) })

        setContentView(ScrollView(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#3B1670"), Color.parseColor("#150C2E"), Color.parseColor("#07060D"))
            )
            isFillViewport = true
            addView(root)
        })

        // animasi masuk, kartu muncul satu per satu
        for (i in 0 until root.childCount) {
            val view: View = root.getChildAt(i)
            view.alpha = 0f
            view.translationY = dp(30).toFloat()
            view.animate().alpha(1f).translationY(0f).setStartDelay(i * 80L).setDuration(450).start()
        }
    }

    private fun wide(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun box(fill: String, line: String, width: Int, radius: Int) = GradientDrawable().apply {
        setColor(Color.parseColor(fill))
        setStroke(dp(width), Color.parseColor(line))
        cornerRadius = dp(radius).toFloat()
    }

    private fun card(line: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = box("#1EFFFFFF", line, 2, 22)
    }

    private fun text(value: String, size: Float, color: String) = TextView(this).apply {
        text = value
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor(color))
    }

    private fun heading(value: String, color: String) = text(value, 12f, color).apply { letterSpacing = 0.2f }

    private fun bold(value: String, size: Float) = text(value, size, "#FFFFFF").apply {
        setTypeface(typeface, Typeface.BOLD)
    }
}
