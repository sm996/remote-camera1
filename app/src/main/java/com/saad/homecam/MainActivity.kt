package com.saad.homecam

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var pass: EditText
    private lateinit var front: CheckBox
    private lateinit var toggle: Button

    private val prefs by lazy { getSharedPreferences("homecam", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        root.addView(TextView(this).apply { text = "HomeCam"; textSize = 26f })
        root.addView(TextView(this).apply {
            text = "Turns this phone into a security camera.\nUsername: admin"
        })

        var pw = prefs.getString("password", null)
        if (pw == null) {
            val chars = "abcdefghjkmnpqrstuvwxyz23456789"
            val r = SecureRandom()
            pw = (1..8).map { chars[r.nextInt(chars.length)] }.joinToString("")
            prefs.edit().putString("password", pw).apply()
        }
        pass = EditText(this).apply { setText(pw); hint = "Password (min 6 characters)" }
        root.addView(pass)

        front = CheckBox(this).apply {
            text = "Use front camera"
            isChecked = prefs.getBoolean("front", false)
        }
        root.addView(front)

        toggle = Button(this).apply { setOnClickListener { onToggle() } }
        root.addView(toggle)

        status = TextView(this).apply { textSize = 16f; setPadding(0, pad, 0, 0) }
        root.addView(status)

        root.addView(TextView(this).apply {
            setPadding(0, pad, 0, 0)
            text = "Tips:\n" +
                "- Keep the phone plugged in to power.\n" +
                "- Settings > Battery: set HomeCam to \"Unrestricted\" so it is not killed.\n" +
                "- To watch away from home, install the free Tailscale app on both phones " +
                "instead of opening router ports."
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun onToggle() {
        if (CamService.running) {
            stopService(Intent(this, CamService::class.java))
            toggle.postDelayed({ refresh() }, 300)
            return
        }
        val p = pass.text.toString()
        if (p.length < 6) {
            Toast.makeText(this, "Password must be at least 6 characters", Toast.LENGTH_LONG).show()
            return
        }
        prefs.edit().putString("password", p).putBoolean("front", front.isChecked).apply()

        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            needed.add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) needed.add(Manifest.permission.POST_NOTIFICATIONS)

        if (needed.isNotEmpty() && Build.VERSION.SDK_INT >= 23) {
            requestPermissions(needed.toTypedArray(), 1)
        } else {
            startCam()
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCam()
        } else {
            Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
        }
    }

    private fun startCam() {
        val i = Intent(this, CamService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        toggle.postDelayed({ refresh() }, 500)
    }

    private fun refresh() {
        val on = CamService.running
        toggle.text = if (on) "Stop camera" else "Start camera"
        status.text = if (on) {
            "LIVE\nOpen in any browser on the same Wi-Fi:\nhttp://${localIp()}:${CamService.PORT}\n" +
                "Username: admin\nPassword: ${prefs.getString("password", "")}"
        } else "Stopped"
    }

    private fun localIp(): String {
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) return addr.hostAddress ?: continue
                }
            }
        } catch (e: Exception) {}
        return "your-phone-ip"
    }
}
