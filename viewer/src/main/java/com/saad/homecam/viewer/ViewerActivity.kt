package com.saad.homecam.viewer

import android.app.Activity
import android.graphics.BitmapFactory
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.saad.homecam.relay.CloudRelayClient
import com.saad.homecam.relay.RelayCrypto
import java.net.URI

class ViewerActivity : Activity() {

    private val preferences by lazy { getSharedPreferences("viewer", MODE_PRIVATE) }

    private lateinit var address: EditText
    private lateinit var port: EditText
    private lateinit var username: EditText
    private lateinit var password: EditText
    private lateinit var message: TextView
    private lateinit var form: LinearLayout
    private lateinit var localFields: LinearLayout
    private lateinit var relayFields: LinearLayout
    private lateinit var relayMode: android.widget.CheckBox
    private lateinit var relayEndpoint: EditText
    private lateinit var pairingCode: EditText
    private lateinit var watchButton: Button
    private lateinit var disconnectButton: Button
    private lateinit var webView: WebView
    private lateinit var cloudImage: ImageView
    private var cloudRelay: CloudRelayClient? = null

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
            text = "Watch over the same Wi-Fi, or enable the encrypted cloud relay in HomeCam " +
                "to view remotely without a VPN."
            setPadding(0, padding / 2, 0, padding / 2)
        })

        relayMode = android.widget.CheckBox(this).apply {
            text = "Connect through secure cloud relay"
            isChecked = preferences.getBoolean("relayMode", false)
        }
        root.addView(relayMode)

        form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        localFields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        address = field("Camera IP or host", "100.x.x.x", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        address.setText(preferences.getString("address", ""))
        localFields.addView(address)

        port = field("Port", "8080", InputType.TYPE_CLASS_NUMBER)
        port.setText(preferences.getString("port", "8080"))
        localFields.addView(port)

        username = field("Username", "admin", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME)
        username.setText(preferences.getString("username", "admin"))
        localFields.addView(username)

        password = field(
            "Camera password",
            "Enter the password set in HomeCam",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        localFields.addView(password)

        relayFields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (relayMode.isChecked) View.VISIBLE else View.GONE
        }
        relayEndpoint = field(
            "Relay HTTPS URL",
            "https://homecam-relay.example.workers.dev",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        )
        relayEndpoint.setText(preferences.getString("relayEndpoint", ""))
        relayFields.addView(relayEndpoint)
        pairingCode = field(
            "Private pairing code",
            "Paste the code shared from HomeCam",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        )
        relayFields.addView(pairingCode)
        form.addView(localFields)
        form.addView(relayFields)
        relayMode.setOnCheckedChangeListener { _, checked ->
            localFields.visibility = if (checked) View.GONE else View.VISIBLE
            relayFields.visibility = if (checked) View.VISIBLE else View.GONE
            preferences.edit().putBoolean("relayMode", checked).apply()
        }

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
        cloudImage = ImageView(this).apply {
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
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
        root.addView(cloudImage, LinearLayout.LayoutParams(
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
        if (relayMode.isChecked) {
            connectRelay()
            return
        }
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

    private fun connectRelay() {
        val endpoint = relayEndpoint.text.toString().trim()
        val code = pairingCode.text.toString().trim()
        if (!validRelayUrl(endpoint)) {
            relayEndpoint.error = "Enter the relay's HTTPS base URL"
            return
        }
        if (!RelayCrypto.isValidPairingCode(code)) {
            pairingCode.error = "Enter the complete private code from HomeCam"
            return
        }

        preferences.edit().putString("relayEndpoint", endpoint).apply()
        message.text = "Connecting securely to the relay…"
        form.visibility = View.GONE
        disconnectButton.visibility = View.VISIBLE
        cloudImage.visibility = View.VISIBLE
        try {
            cloudRelay = CloudRelayClient(
                endpoint,
                code,
                CloudRelayClient.Role.VIEWER,
                onState = { state -> runOnUiThread { message.text = state } },
                onFrame = { bytes ->
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bitmap != null) {
                        runOnUiThread {
                            cloudImage.setImageBitmap(bitmap)
                            message.text = "Live through encrypted relay"
                        }
                    }
                }
            ).also { it.start() }
        } catch (e: Exception) {
            cloudRelay = null
            form.visibility = View.VISIBLE
            disconnectButton.visibility = View.GONE
            cloudImage.visibility = View.GONE
            message.text = e.message ?: "Could not connect to relay"
        }
    }

    private fun validRelayUrl(value: String): Boolean {
        val uri = try {
            URI(value)
        } catch (e: Exception) {
            return false
        }
        return uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() &&
            uri.userInfo == null &&
            uri.query == null &&
            uri.fragment == null &&
            (uri.path.isNullOrEmpty() || uri.path == "/")
    }

    private fun disconnect() {
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.tag = null
        cloudRelay?.stop()
        cloudRelay = null
        cloudImage.setImageDrawable(null)
        webView.visibility = View.GONE
        cloudImage.visibility = View.GONE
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
                message.text = "Could not connect. Check the address and confirm HomeCam is streaming."
            }
        }
    }

    override fun onDestroy() {
        cloudRelay?.stop()
        webView.stopLoading()
        webView.destroy()
        super.onDestroy()
    }

    private data class Credentials(val username: String, val password: String)
}
