package com.suaraku.app

import android.app.Activity
import android.app.Dialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Jendela pilih game: kotak berikon, bisa dicari. Isi daftar: (nama, paket). */
fun showGamePicker(activity: Activity, apps: List<Pair<String, String>>, onPick: (String) -> Unit) {
    val density = activity.resources.displayMetrics.density
    fun dp(v: Int) = (v * density).toInt()
    fun box(color: String, radius: Int) = GradientDrawable().apply {
        setColor(Color.parseColor(color))
        cornerRadius = dp(radius).toFloat()
    }

    val dialog = Dialog(activity)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    var shown = apps

    val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val (name, pkg) = shown[i]
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(6), dp(12), dp(6), dp(10))
                background = box("#12403C", 18)
            }
            val icon = ImageView(activity)
            try {
                icon.setImageDrawable(activity.packageManager.getApplicationIcon(pkg))
            } catch (_: PackageManager.NameNotFoundException) {
                icon.setImageResource(android.R.drawable.ic_media_play)
            }
            cell.addView(icon, LinearLayout.LayoutParams(dp(48), dp(48)))
            cell.addView(TextView(activity).apply {
                text = name
                textSize = 12f
                setLines(2)
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#E8FFF9"))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            return cell
        }
    }

    val root = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(18), dp(16), dp(12))
        background = box("#0A2624", 26).apply { setStroke(dp(2), Color.parseColor("#2DD4BF")) }
    }
    root.addView(TextView(activity).apply {
        text = "🎮 Pilih game"
        textSize = 20f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor("#5EEAD4"))
    })
    val search = EditText(activity).apply {
        hint = "Cari game…"
        setSingleLine()
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#6FA8A0"))
        background = box("#061918", 16)
        setPadding(dp(14), dp(10), dp(14), dp(10))
    }
    search.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {
            shown = apps.filter { it.first.contains(t ?: "", ignoreCase = true) }
            adapter.notifyDataSetChanged()
        }
        override fun afterTextChanged(t: Editable?) {}
    })
    root.addView(search, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

    val grid = GridView(activity).apply {
        numColumns = 3
        horizontalSpacing = dp(8)
        verticalSpacing = dp(8)
        this.adapter = adapter
        setOnItemClickListener { _, _, i, _ ->
            dialog.dismiss()
            onPick(shown[i].second)
        }
    }
    val height = (activity.resources.displayMetrics.heightPixels * 0.55f).toInt()
    root.addView(grid, LinearLayout.LayoutParams(-1, height).apply { topMargin = dp(12) })

    dialog.setContentView(root)
    dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    dialog.show()
    dialog.window?.setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), -2)
    root.alpha = 0f
    root.scaleX = 0.85f
    root.scaleY = 0.85f
    root.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).start()
}
