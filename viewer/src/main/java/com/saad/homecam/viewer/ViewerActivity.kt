package com.saad.homecam.viewer

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.webkit.HttpAuthHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.net.URI

class ViewerActivity : Activity() {

    private val preferences by lazy { getSharedPreferences("viewer", MODE_PRIVATE) }

    private lateinit var address: EditText
    private lateinit var port: EditText
    private lateinit var username: EditText
    private lateinit var password: EditText
    private lateinit var message: TextView
    private lateinit var form: LinearLayout
    private lateinit var watchButton: Button
    private lateinit var disconnectButton: Button
    private lateinit var webView: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val padding = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(Color.WHITE)
        }

        root.addView(TextView(this).apply {
            text = "HomeCam Viewer"
            textSize = 26f
        })
        root.addView(TextView(this).apply {
            text = "Connect to the camera phone's Tailscale IP (100.x.x.x) or Wi-Fi IP. " +
                "Both phones must be on the same Tailscale account for remote viewing."
            setPadding(0, padding / 2, 0, padding / 2)
        })

        form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        address = field("Camera IP or host", "100.x.x.x", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        address.setText(preferences.getString("address", ""))
        form.addView(address)

        port = field("Port", "8080", InputType.TYPE_CLASS_NUMBER)
        port.setText(preferences.getString("port", "8080"))
        form.addView(port)

        username = field("Username", "admin", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME)
        username.setText(preferences.getString("username", "admin"))
        form.addView(username)

        password = field(
            "Camera password",
            "Enter the password set in HomeCam",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        form.addView(password)

        message = TextView(this).apply {
            setPadding(0, padding / 2, 0, padding / 2)
        }
        root.addView(message)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = false
            webViewClient = cameraWebViewClient()
            webChromeClient = WebChromeClient()
            visibility = View.GONE
        }

        watchButton = Button(this).apply {
            text = "Watch live"
            setOnClickListener { connect() }
        }
        form.addView(watchButton)
        root.addView(form)
        disconnectButton = Button(this).apply {
            text = "Disconnect"
            visibility = View.GONE
            setOnClickListener { disconnect() }
        }
        root.addView(disconnectButton)
        root.addView(webView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        setContentView(root)
    }

    private fun field(label: String, hintText: String, inputType: Int) =
        EditText(this).apply {
            hint = "$label — $hintText"
            this.inputType = inputType
            setSingleLine(true)
        }

    private fun connect() {
        val host = address.text.toString().trim()
        val portNumber = port.text.toString().toIntOrNull()
        val user = username.text.toString().trim()
        val pass = password.text.toString()

        if (!host.matches(Regex("[A-Za-z0-9.-]+")) ||
            runCatching { URI("http://$host/").host }.getOrNull() == null
        ) {
            address.error = "Enter an IP address or hostname without http://"
            return
        }
        if (portNumber == null || portNumber !in 1..65535) {
            port.error = "Enter a port from 1 to 65535"
            return
        }
        if (user.isEmpty() || pass.isEmpty()) {
            Toast.makeText(this, "Enter the HomeCam username and password", Toast.LENGTH_LONG).show()
            return
        }

        preferences.edit()
            .putString("address", host)
            .putString("port", portNumber.toString())
            .putString("username", user)
            .apply()

        webView.tag = Credentials(user, pass)
        message.text = "Connecting to $host:$portNumber…"
        form.visibility = View.GONE
        disconnectButton.visibility = View.VISIBLE
        webView.visibility = View.VISIBLE
        webView.loadUrl("http://$host:$portNumber/")
    }

    private fun disconnect() {
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.tag = null
        webView.visibility = View.GONE
        form.visibility = View.VISIBLE
        disconnectButton.visibility = View.GONE
        message.text = ""
        password.text.clear()
    }

    private fun cameraWebViewClient() = object : WebViewClient() {
        override fun onReceivedHttpAuthRequest(
            view: WebView,
            handler: HttpAuthHandler,
            host: String,
            realm: String
        ) {
            val credentials = view.tag as? Credentials
            if (credentials == null) {
                handler.cancel()
                message.text = "Missing camera credentials. Return and enter them again."
            } else {
                handler.proceed(credentials.username, credentials.password)
                message.text = "Connected to live camera"
            }
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: android.webkit.WebResourceError
        ) {
            if (request.isForMainFrame) {
                message.text = "Could not connect. Check the camera address, Tailscale, and that HomeCam is streaming."
            }
        }
    }

    override fun onDestroy() {
        webView.stopLoading()
        webView.destroy()
        super.onDestroy()
    }

    private data class Credentials(val username: String, val password: String)
}
