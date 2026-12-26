package com.stardive.android

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import java.util.Locale

class MainActivity : Activity() {
    override fun attachBaseContext(base: Context) {
        val config = Configuration(base.resources.configuration).apply { setLocale(Locale(L.lang(base))) }
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    // Redraw on return so the check marks match what was just granted.
    override fun onResume() { super.onResume(); render() }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) = render()

    private fun render() {
        val prefs = getSharedPreferences("stardive", MODE_PRIVATE)
        fun t(id: Int) = L.t(this, id)
        fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun LinearLayout.add(v: View, gap: Int = 24) = addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap })
        fun label(value: String, size: Float) = TextView(this).apply {
            text = value; textSize = size; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        }
        fun button(value: String, strong: Boolean, action: () -> Unit) =
            Button(this).apply { text = value; glass(strong); setOnClickListener { action() } }
        fun card() = column().apply {
            background = glassShape(70f, Color.argb(30, 255, 255, 255)); setPadding(40, 24, 40, 40)
        }

        val page = column().apply { setPadding(48, 72, 48, 48) }
        page.add(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) })
        page.add(label("Foxdive", 34f))
        page.add(label(t(L.TAG), 15f), 4)

        val languages = LinearLayout(this)
        for ((code, name) in L.names) languages.addView(
            button(name, code == L.lang(this)) { prefs.edit().putString("lang", code).apply(); recreate() },
            LinearLayout.LayoutParams(-2, -2).apply { marginEnd = 16 })
        page.add(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(languages) }, 48)

        val setup = card()
        setup.add(label(t(L.SETUP), 20f))
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == 0
        val access = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.contains("$packageName/") == true
        fun mark(done: Boolean, id: Int) = (if (done) "✓  " else "○  ") + t(id)
        setup.add(button("1   " + mark(mic, L.MIC), !mic) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1) })
        setup.add(button("2   " + mark(access, L.ACCESS), !access) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        page.add(setup, 36)

        val keyCard = card()
        val key = EditText(this).apply {
            hint = "3   " + t(L.KEY); setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("key", ""))
        }
        keyCard.add(key)
        keyCard.add(button(t(L.SAVE), true) {
            prefs.edit().putString("key", key.text.toString().trim()).apply()
            Toast.makeText(this, t(L.SAVED), Toast.LENGTH_SHORT).show()
        })
        page.add(keyCard, 36)

        window.statusBarColor = Color.rgb(18, 15, 38)
        setContentView(FrameLayout(this).apply {
            addView(Backdrop(context))
            addView(ScrollView(context).apply { fitsSystemWindows = true; addView(page) })
        })
    }
}
