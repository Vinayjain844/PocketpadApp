package com.pocketpad.remote

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * PocketPad Native Android Controller.
 *
 * Talks directly to the Python server.py WebSocket protocol on local LAN,
 * phone hotspot, Windows Mobile Hotspot, or USB tethering.
 *
 * Native bonuses:
 *   - Hardware Volume Up / Down keys send Left / Right mouse clicks.
 *   - Screen-on keepalive while app is open.
 *   - Tactile haptic clicks.
 *   - 60 Hz relative delta batching with pointer acceleration.
 */
class MainActivity : AppCompatActivity() {

    private val client = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .build()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var webSocket: WebSocket? = null
    private var connected = false
    private var intentionalClose = false
    private var reconnectAttempt = 0
    private var sensitivity = 1.4f

    // 60 Hz batching accumulators
    private var pendingDx = 0f
    private var pendingDy = 0f
    private var pendingScrollY = 0f

    // Multi-touch gesture tracking
    private var lastX = 0f
    private var lastY = 0f
    private var lastMidY = 0f
    private var touchStartMs = 0L
    private var lastTapMs = 0L
    private var maxPointers = 0
    private var movedDist = 0f
    private var dragging = false
    private var lastStripY: Float? = null

    private lateinit var statusText: TextView
    private lateinit var latencyText: TextView
    private lateinit var hostInput: EditText
    private lateinit var pinInput: EditText
    private lateinit var connectBtn: Button
    private lateinit var typeInput: EditText
    private lateinit var sensText: TextView
    private var vibrator: Vibrator? = null

    private val flushRunnable = object : Runnable {
        override fun run() {
            if (connected) {
                if (abs(pendingDx) > 0.05f || abs(pendingDy) > 0.05f) {
                    sendJson(JSONObject().apply {
                        put("t", "m")
                        put("dx", pendingDx)
                        put("dy", pendingDy)
                    })
                    pendingDx = 0f
                    pendingDy = 0f
                }
                if (abs(pendingScrollY) > 0.02f) {
                    sendJson(JSONObject().apply {
                        put("t", "s")
                        put("dx", 0f)
                        put("dy", pendingScrollY)
                    })
                    pendingScrollY = 0f
                }
            }
            mainHandler.postDelayed(this, 16L)
        }
    }

    private val pingRunnable = object : Runnable {
        override fun run() {
            if (connected) {
                sendJson(JSONObject().apply {
                    put("t", "ping")
                    put("ts", System.currentTimeMillis())
                })
            }
            mainHandler.postDelayed(this, 2500L)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        val prefs = getSharedPreferences("pocketpad", Context.MODE_PRIVATE)

        statusText = findViewById(R.id.statusText)
        latencyText = findViewById(R.id.latencyText)
        hostInput = findViewById(R.id.hostInput)
        pinInput = findViewById(R.id.pinInput)
        connectBtn = findViewById(R.id.connectBtn)
        typeInput = findViewById(R.id.typeInput)
        sensText = findViewById(R.id.sensText)

        hostInput.setText(prefs.getString("host", "192.168.137.1:8765"))
        pinInput.setText(prefs.getString("pin", ""))
        sensitivity = prefs.getFloat("sens", 1.4f)
        sensText.text = String.format("%.1fx", sensitivity)

        val sensBar = findViewById<SeekBar>(R.id.sensBar)
        sensBar.progress = ((sensitivity - 0.5f) * 10f).toInt().coerceIn(0, 25)
        sensBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                sensitivity = 0.5f + progress * 0.1f
                sensText.text = String.format("%.1fx", sensitivity)
                prefs.edit().putFloat("sens", sensitivity).apply()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        connectBtn.setOnClickListener {
            if (connected) {
                disconnect()
            } else {
                val rawHost = hostInput.text.toString().trim()
                val pin = pinInput.text.toString().trim()
                val hasToken = rawHost.contains("token=")
                if (rawHost.isEmpty() || (!hasToken && pin.length != 6)) {
                    Toast.makeText(this, "Enter laptop IP:port + 6-digit PIN, or paste pairing URL", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                prefs.edit().putString("host", rawHost).putString("pin", pin).apply()
                reconnectAttempt = 0
                connect(rawHost, pin)
            }
        }

        findViewById<Button>(R.id.leftBtn).setOnClickListener {
            haptic()
            sendClick("left", "click")
        }
        findViewById<Button>(R.id.rightBtn).setOnClickListener {
            haptic()
            sendClick("right", "click")
        }

        val submitText = {
            val txt = typeInput.text.toString()
            if (txt.isNotEmpty()) {
                sendJson(JSONObject().apply {
                    put("t", "txt")
                    put("v", txt)
                })
                typeInput.setText("")
            }
        }
        findViewById<Button>(R.id.sendTextBtn).setOnClickListener { submitText() }
        typeInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitText()
                true
            } else false
        }

        findViewById<Button>(R.id.escBtn).setOnClickListener { sendKey("escape") }
        findViewById<Button>(R.id.bkspBtn).setOnClickListener { sendKey("backspace") }
        findViewById<Button>(R.id.enterBtn).setOnClickListener { sendKey("enter") }
        findViewById<Button>(R.id.upBtn).setOnClickListener { sendKey("up") }
        findViewById<Button>(R.id.downBtn).setOnClickListener { sendKey("down") }

        val touchpad = findViewById<View>(R.id.touchpadView)
        touchpad.setOnTouchListener { _, event -> handleTouch(event) }

        val scrollStrip = findViewById<View>(R.id.scrollStrip)
        scrollStrip.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> lastStripY = event.y
                MotionEvent.ACTION_MOVE -> {
                    lastStripY?.let { prev -> pendingScrollY += (event.y - prev) * 0.14f }
                    lastStripY = event.y
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> lastStripY = null
            }
            true
        }

        mainHandler.post(flushRunnable)
        mainHandler.post(pingRunnable)
    }

    private fun handleTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartMs = System.currentTimeMillis()
                movedDist = 0f
                maxPointers = 1
                lastX = e.x
                lastY = e.y
                if (touchStartMs - lastTapMs < 280L) {
                    dragging = true
                    haptic()
                    sendClick("left", "down")
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = maxOf(maxPointers, e.pointerCount)
                if (e.pointerCount >= 2) {
                    lastMidY = (e.getY(0) + e.getY(1)) / 2f
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount == 1) {
                    val dx = e.x - lastX
                    val dy = e.y - lastY
                    lastX = e.x
                    lastY = e.y
                    val dist = hypot(dx, dy)
                    movedDist += dist
                    val accel = 1f + min(dist, 24f) * 0.045f
                    pendingDx += dx * sensitivity * accel
                    pendingDy += dy * sensitivity * accel
                } else if (e.pointerCount >= 2) {
                    val midY = (e.getY(0) + e.getY(1)) / 2f
                    val dy = midY - lastMidY
                    lastMidY = midY
                    movedDist += abs(dy)
                    pendingScrollY += dy * 0.12f
                }
            }
            MotionEvent.ACTION_UP -> {
                val elapsed = System.currentTimeMillis() - touchStartMs
                if (dragging) {
                    sendClick("left", "up")
                    dragging = false
                } else if (elapsed < 260L && movedDist < 18f) {
                    haptic()
                    if (maxPointers == 1) {
                        sendClick("left", "click")
                        lastTapMs = System.currentTimeMillis()
                    } else {
                        sendClick("right", "click")
                    }
                }
                maxPointers = 0
            }
        }
        return true
    }

    // Hardware volume keys mapped to Left / Right mouse click
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (connected) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                haptic()
                sendClick("left", "click")
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                haptic()
                sendClick("right", "click")
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun connect(host: String, pin: String) {
        intentionalClose = false
        webSocket?.close(1000, "Reconnect")
        val noScheme = host.removePrefix("http://").removePrefix("https://").removePrefix("ws://").removePrefix("wss://")
        val hostPart = noScheme.substringBefore("/").substringBefore("?")
        val tokenMatch = Regex("[?&]token=([^&]+)").find(noScheme)
        val url = if (tokenMatch != null) {
            "ws://$hostPart/ws?token=${tokenMatch.groupValues[1]}"
        } else {
            "ws://$hostPart/ws?pin=$pin"
        }
        setUiStatus("Connecting...", false)

        val request = Request.Builder().url(url).build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                reconnectAttempt = 0
                connected = true
                runOnUiThread {
                    setUiStatus("Connected", true)
                    connectBtn.text = "Disconnect"
                }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                try {
                    val obj = JSONObject(text)
                    when (obj.optString("t")) {
                        "pong" -> {
                            val rtt = (System.currentTimeMillis() - obj.optLong("ts", System.currentTimeMillis())).coerceAtLeast(0L)
                            runOnUiThread { latencyText.text = "$rtt ms" }
                        }
                        "error", "revoked" -> {
                            val msg = obj.optString("message", obj.optString("reason", "Rejected by host"))
                            intentionalClose = true
                            runOnUiThread {
                                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                } catch (_: Exception) {}
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                connected = false
                runOnUiThread {
                    setUiStatus(if (code == 4401) "Invalid PIN" else "Disconnected", false)
                    connectBtn.text = "Pair"
                    latencyText.text = "-- ms"
                }
                if (!intentionalClose && code !in listOf(4401, 4403, 4409)) {
                    scheduleReconnect(host, pin)
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                connected = false
                runOnUiThread {
                    setUiStatus("Unreachable", false)
                    connectBtn.text = "Pair"
                    latencyText.text = "-- ms"
                }
                if (!intentionalClose) {
                    scheduleReconnect(host, pin)
                }
            }
        })
    }

    private fun scheduleReconnect(host: String, pin: String) {
        val delay = (1000L * (1L shl min(reconnectAttempt, 3))).coerceAtMost(8000L)
        reconnectAttempt += 1
        mainHandler.postDelayed({
            if (!intentionalClose && !connected) connect(host, pin)
        }, delay)
    }

    private fun disconnect() {
        intentionalClose = true
        webSocket?.close(1000, "User disconnect")
        connected = false
        setUiStatus("Disconnected", false)
        connectBtn.text = "Pair"
        latencyText.text = "-- ms"
    }

    private fun setUiStatus(label: String, isOk: Boolean) {
        statusText.text = label
        statusText.setTextColor(getColor(if (isOk) R.color.pp_ok else R.color.pp_muted))
    }

    private fun sendClick(button: String, action: String) {
        sendJson(JSONObject().apply {
            put("t", "c")
            put("b", button)
            put("a", action)
        })
    }

    private fun sendKey(key: String) {
        sendJson(JSONObject().apply {
            put("t", "k")
            put("k", key)
        })
    }

    private fun sendJson(obj: JSONObject) {
        if (connected) {
            webSocket?.send(obj.toString())
        }
    }

    private fun haptic() {
        vibrator?.vibrate(VibrationEffect.createOneShot(14, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    override fun onDestroy() {
        intentionalClose = true
        mainHandler.removeCallbacksAndMessages(null)
        webSocket?.close(1000, "Destroyed")
        super.onDestroy()
    }
}
