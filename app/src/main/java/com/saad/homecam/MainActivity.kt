package com.saad.homecam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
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
    private lateinit var rotBtn: Button
    private lateinit var protectBtn: Button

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

        rotBtn = Button(this).apply {
            setOnClickListener {
                val next = (prefs.getInt("rotation", 0) + 1) % 4
                prefs.edit().putInt("rotation", next).apply()
                updateRotLabel()
            }
        }
        root.addView(rotBtn)
        updateRotLabel()

        toggle = Button(this).apply { setOnClickListener { onToggle() } }
        root.addView(toggle)

        status = TextView(this).apply { textSize = 16f; setPadding(0, pad, 0, 0) }
        root.addView(status)

        root.addView(TextView(this).apply {
            setPadding(0, pad, 0, 0)
            textSize = 18f
            text = "Keep it running (do all three once)"
        })
        root.addView(Button(this).apply {
            text = "1. Allow background battery use"
            setOnClickListener { requestBatteryExemption() }
        })
        root.addView(Button(this).apply {
            text = "2. Allow unrestricted mobile data"
            setOnClickListener { requestDataExemption() }
        })
        protectBtn = Button(this).apply { setOnClickListener { requestUninstallProtection() } }
        root.addView(protectBtn)

        root.addView(TextView(this).apply {
            setPadding(0, pad, 0, 0)
            text = "Tips:\n" +
                "- Keep the phone plugged in to power.\n" +
                "- To watch from anywhere (mobile data, other Wi-Fi), install the free Tailscale " +
                "app on this phone and on your viewing phone, sign in to the same account, and " +
                "open the Tailscale address shown above (the one starting with 100.).\n" +
                "- Do not open router ports."
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            status.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        status.postDelayed(ticker, 1000)
    }

    override fun onPause() {
        super.onPause()
        status.removeCallbacks(ticker)
    }

    private fun updateRotLabel() {
        val deg = prefs.getInt("rotation", 0) * 90
        rotBtn.text = "Picture rotation: $deg° (tap to change, applies on next start)"
    }

    private fun openSettings(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "This phone has no such settings screen", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestBatteryExemption() {
        if (Build.VERSION.SDK_INT < 23) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Already allowed", Toast.LENGTH_SHORT).show()
        } else {
            openSettings(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        }
    }

    private fun requestDataExemption() {
        if (Build.VERSION.SDK_INT < 24) {
            Toast.makeText(this, "Not needed on this Android version", Toast.LENGTH_LONG).show()
            return
        }
        openSettings(
            Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, Uri.parse("package:$packageName"))
        )
    }

    private fun adminComponent() = ComponentName(this, AdminReceiver::class.java)

    private fun isProtected(): Boolean {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(adminComponent())
    }

    private fun requestUninstallProtection() {
        if (isProtected()) {
            Toast.makeText(this, "Uninstall protection is on", Toast.LENGTH_SHORT).show()
            return
        }
        val i = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent())
            .putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "While this is on, HomeCam cannot be uninstalled until you switch it off here."
            )
        openSettings(i)
    }

    private fun onToggle() {
        if (CamService.running) {
            askPasswordToStop()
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

    private fun askPasswordToStop() {
        val input = EditText(this).apply {
            hint = "Password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle("Enter password to stop the camera")
            .setView(input)
            .setPositiveButton("Stop") { _, _ ->
                if (input.text.toString() == prefs.getString("password", null)) {
                    stopService(Intent(this, CamService::class.java))
                    toggle.postDelayed({ refresh() }, 300)
                } else {
                    Toast.makeText(this, "Wrong password", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCam()
        } else {
            Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
            if (Build.VERSION.SDK_INT >= 23 && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                // permanently denied: send the user to the app's settings page
                openSettings(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                )
            }
        }
    }

    private fun startCam() {
        val i = Intent(this, CamService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        toggle.postDelayed({ refresh() }, 500)
    }

    private fun refresh() {
        val on = CamService.running
        toggle.text = if (on) "Stop camera (needs password)" else "Start camera"
        // hide the password box while running so the stop-lock means something
        pass.visibility = if (on) View.GONE else View.VISIBLE
        protectBtn.text = if (isProtected()) "3. Uninstall protection: ON" else "3. Turn on uninstall protection"
        val err = CamService.lastError
        status.text = if (on) {
            "LIVE\nOpen one of these in a browser (Wi-Fi address for home, 100.x for Tailscale):\n" +
                addresses() + "Username: admin\nPassword: the one you set" +
                (if (err != null) "\n\nProblem: $err" else "")
        } else if (err != null) "Stopped: $err" else "Stopped"
    }

    private fun addresses(): String {
        val sb = StringBuilder()
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        sb.append("  ").append(ni.name).append(": http://")
                            .append(addr.hostAddress).append(":").append(CamService.PORT).append("\n")
                    }
                }
            }
        } catch (e: Exception) {}
        if (sb.isEmpty()) sb.append("  (no network address found)\n")
        return sb.toString()
    }
}
