package com.mcvoice.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var etName: EditText
    private lateinit var etRoom: EditText
    private lateinit var etServer: EditText
    private lateinit var cbHost: CheckBox
    private lateinit var tvRange: TextView
    private lateinit var seek: SeekBar
    private lateinit var cbEcho: CheckBox
    private lateinit var tvCave: TextView
    private lateinit var seekCave: SeekBar
    private lateinit var cbOverlay: CheckBox
    private lateinit var cbSelf: CheckBox
    private lateinit var btnDeaf: Button
    private lateinit var btnConnect: Button
    private lateinit var btnMute: Button
    private lateinit var tvHelp: TextView
    private lateinit var tvStatus: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 500)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun field(hint: String, saved: String): EditText = EditText(this).apply {
        this.hint = hint
        setText(saved)
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("mcvoz", Context.MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(40), dp(18), dp(24))
        }

        root.addView(TextView(this).apply {
            text = "MC Voz"
            textSize = 26f
        })
        root.addView(TextView(this).apply {
            text = "Chat de voz de proximidad para Minecraft Bedrock"
            textSize = 14f
            setPadding(0, 0, 0, dp(12))
        })

        etName = field("Tu gamertag (igual que en Minecraft)", prefs.getString("name", "") ?: "")
        etRoom = field("Código de sala (el mismo para todos)", prefs.getString("room", "") ?: "")
        etServer = field(
            "Servidor relé (ej: mi-relay.onrender.com)",
            prefs.getString("server", "") ?: ""
        )
        etServer.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        root.addView(etName)
        root.addView(etRoom)
        root.addView(etServer)

        cbHost = CheckBox(this).apply {
            text = "Soy el anfitrión (el dueño del mundo)"
            isChecked = prefs.getBoolean("host", false)
            setOnCheckedChangeListener { _, _ -> refresh() }
        }
        root.addView(cbHost)

        tvRange = TextView(this).apply { setPadding(0, dp(12), 0, 0) }
        seek = SeekBar(this).apply {
            max = 56   // 8..64 bloques
            progress = prefs.getInt("range", 32) - 8
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    VoiceEngine.maxDist = (p + 8).toFloat()
                    tvRange.text = "Alcance de la voz: ${p + 8} bloques"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    prefs.edit().putInt("range", s!!.progress + 8).apply()
                }
            })
        }
        VoiceEngine.maxDist = (seek.progress + 8).toFloat()
        tvRange.text = "Alcance de la voz: ${seek.progress + 8} bloques"
        root.addView(tvRange)
        root.addView(seek)

        cbEcho = CheckBox(this).apply {
            text = "Eco en cuevas"
            isChecked = prefs.getBoolean("echo", true)
            VoiceEngine.caveEcho = isChecked
            setOnCheckedChangeListener { _, checked ->
                VoiceEngine.caveEcho = checked
                prefs.edit().putBoolean("echo", checked).apply()
            }
        }
        tvCave = TextView(this)
        seekCave = SeekBar(this).apply {
            max = 64   // altura Y de 0 a 64
            progress = prefs.getInt("caveY", 50)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    VoiceEngine.caveY = p.toFloat()
                    tvCave.text = "El eco empieza bajo la altura Y = $p"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    prefs.edit().putInt("caveY", s!!.progress).apply()
                }
            })
        }
        VoiceEngine.caveY = seekCave.progress.toFloat()
        tvCave.text = "El eco empieza bajo la altura Y = ${seekCave.progress}"
        root.addView(cbEcho)
        root.addView(tvCave)
        root.addView(seekCave)

        cbOverlay = CheckBox(this).apply {
            text = "Botones flotantes para silenciar en el juego"
            isChecked = prefs.getBoolean("overlay", true)
            setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean("overlay", c).apply() }
        }
        cbSelf = CheckBox(this).apply {
            text = "Escucharme a mí mismo (prueba, usá auriculares)"
            isChecked = false
            VoiceEngine.selfTest = false
            setOnCheckedChangeListener { _, c -> VoiceEngine.selfTest = c }
        }
        root.addView(cbOverlay)
        root.addView(cbSelf)

        btnConnect = Button(this).apply { setOnClickListener { onConnectClicked() } }
        btnMute = Button(this).apply {
            setOnClickListener {
                VoiceEngine.muted = !VoiceEngine.muted
                refresh()
            }
        }
        root.addView(btnConnect)
        btnDeaf = Button(this).apply {
            setOnClickListener {
                VoiceEngine.deafened = !VoiceEngine.deafened
                refresh()
            }
        }
        root.addView(btnMute)
        root.addView(btnDeaf)

        tvHelp = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(12), 0, dp(8))
        }
        tvStatus = TextView(this).apply { textSize = 15f }
        root.addView(tvHelp)
        root.addView(tvStatus)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    private fun refresh() {
        btnConnect.text = if (VoiceEngine.running) "Desconectar" else "Conectar"
        btnMute.text = if (VoiceEngine.muted) "Activar micrófono" else "Silenciar micrófono"
        btnDeaf.text = if (VoiceEngine.deafened) "Activar audio de los demás" else "Silenciar audio de los demás"
        tvStatus.text = VoiceEngine.statusText()
        tvHelp.text = if (cbHost.isChecked) {
            "ANFITRIÓN:\n" +
                "1) En Minecraft: Ajustes > General > desactivá «Requerir WebSockets cifrados».\n" +
                "2) En tu mundo (con trucos activados) escribí en el chat:\n" +
                "   /wsserver localhost:$PORT\n" +
                "Usá auriculares para evitar eco."
        } else {
            "Usá auriculares para evitar eco. El anfitrión es quien conecta Minecraft con /wsserver."
        }
    }

    private fun onConnectClicked() {
        if (VoiceEngine.running) {
            stopService(Intent(this, VoiceService::class.java))
            return
        }
        if (etName.text.isBlank() || etRoom.text.isBlank() || etServer.text.isBlank()) {
            Toast.makeText(this, "Completá gamertag, sala y servidor", Toast.LENGTH_LONG).show()
            return
        }
        prefs.edit()
            .putString("name", etName.text.toString().trim())
            .putString("room", etRoom.text.toString().trim())
            .putString("server", etServer.text.toString().trim())
            .putBoolean("host", cbHost.isChecked)
            .apply()

        val need = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            need += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        if (need.isNotEmpty()) {
            requestPermissions(need.toTypedArray(), 1)
            return
        }
        proceed()
    }

    private fun proceed() {
        if (cbOverlay.isChecked && !Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "Activá «Mostrar sobre otras apps» para MC Voz y volvé a tocar Conectar",
                Toast.LENGTH_LONG
            ).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        begin()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            proceed()
        } else {
            Toast.makeText(this, "Hace falta el permiso del micrófono", Toast.LENGTH_LONG).show()
        }
    }

    private fun begin() {
        val i = Intent(this, VoiceService::class.java)
            .putExtra("server", etServer.text.toString().trim())
            .putExtra("room", etRoom.text.toString().trim())
            .putExtra("name", etName.text.toString().trim())
            .putExtra("host", cbHost.isChecked)
            .putExtra("port", PORT)
            .putExtra("overlay", cbOverlay.isChecked && Settings.canDrawOverlays(this))
        startForegroundService(i)
    }

    companion object {
        const val PORT = 19134
    }
}
