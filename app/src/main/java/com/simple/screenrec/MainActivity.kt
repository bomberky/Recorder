package com.simple.screenrec

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private val reqCapture = 1
    private lateinit var fpsGroup: RadioGroup
    private lateinit var orGroup: RadioGroup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            buildUi()
        } catch (t: Throwable) {
            setContentView(ScrollView(this).apply {
                addView(TextView(this@MainActivity).apply {
                    text = Log.getStackTraceString(t)
                    setTextIsSelectable(true)
                    setPadding(32, 96, 32, 32)
                })
            })
        }
    }

    private fun buildUi() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
        val p = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(p, p * 2, p, p)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        root.addView(TextView(this).apply { text = "FPS"; textSize = 18f })
        fpsGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            listOf(60, 90, 120).forEach { v ->
                addView(RadioButton(this@MainActivity).apply { text = "$v"; id = v })
            }
            check(60)
        }
        root.addView(fpsGroup)
        root.addView(TextView(this).apply { text = "Ориентация"; textSize = 18f })
        orGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(RadioButton(this@MainActivity).apply { text = "Горизонт"; id = 1 })
            addView(RadioButton(this@MainActivity).apply { text = "Вертикаль"; id = 2 })
            check(1)
        }
        root.addView(orGroup)
        root.addView(Button(this).apply {
            text = "СТАРТ"
            setOnClickListener {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                startActivityForResult(mpm.createScreenCaptureIntent(), reqCapture)
            }
        })
        root.addView(Button(this).apply {
            text = "СТОП"
            setOnClickListener {
                startService(Intent(this@MainActivity, RecorderService::class.java).setAction("STOP"))
            }
        })
        root.addView(TextView(this).apply {
            text = "Видео: Movies/ScreenRec"
            setPadding(0, p, 0, 0)
        })
        setContentView(root)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqCapture && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, RecorderService::class.java)
                .putExtra("code", resultCode)
                .putExtra("data", data)
                .putExtra("fps", fpsGroup.checkedRadioButtonId)
                .putExtra("land", orGroup.checkedRadioButtonId == 1)
            startForegroundService(i)
            moveTaskToBack(true)
        }
    }
}
