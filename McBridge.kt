package com.mcvoice.app

import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Servidor WebSocket local al que se conecta Minecraft con /wsserver.
 * Le pregunta la posición de cada jugador con "querytarget".
 */
class McBridge(
    port: Int,
    private val onPos: (String, VoiceEngine.Pos?) -> Unit,
    private val onState: (Boolean) -> Unit,
    private val onFail: (String) -> Unit
) : WebSocketServer(InetSocketAddress(port)) {

    @Volatile private var conn: WebSocket? = null
    private val pending = ConcurrentHashMap<String, String>()

    private fun cmd(line: String, id: String): String =
        JSONObject()
            .put(
                "header", JSONObject()
                    .put("version", 1)
                    .put("requestId", id)
                    .put("messageType", "commandRequest")
                    .put("messagePurpose", "commandRequest")
            )
            .put(
                "body", JSONObject()
                    .put("version", 1)
                    .put("commandLine", line)
                    .put("origin", JSONObject().put("type", "player"))
            )
            .toString()

    fun query(name: String) {
        val c = conn ?: return
        if (!c.isOpen) return
        if (pending.size > 200) pending.clear()
        val id = UUID.randomUUID().toString()
        pending[id] = name
        val safe = name.replace("\"", "")
        c.send(cmd("querytarget @a[name=\"$safe\"]", id))
    }

    override fun onStart() {
        connectionLostTimeout = 0
    }

    override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
        this.conn = conn
        onState(true)
        // Evita que cada consulta escriba mensajes en el chat
        conn.send(cmd("gamerule sendcommandfeedback false", UUID.randomUUID().toString()))
    }

    override fun onClose(conn: WebSocket, code: Int, reason: String, remote: Boolean) {
        if (this.conn === conn) {
            this.conn = null
            onState(false)
        }
    }

    override fun onMessage(conn: WebSocket, message: String) {
        try {
            val o = JSONObject(message)
            val header = o.optJSONObject("header") ?: return
            if (header.optString("messagePurpose") != "commandResponse") return
            val name = pending.remove(header.optString("requestId")) ?: return
            val body = o.optJSONObject("body") ?: return
            if (body.optInt("statusCode", -1) != 0) {
                onPos(name, null)
                return
            }
            val arr = JSONArray(body.optString("details", "[]"))
            if (arr.length() == 0) {
                onPos(name, null)
                return
            }
            val t = arr.getJSONObject(0)
            val p = t.getJSONObject("position")
            onPos(
                name,
                VoiceEngine.Pos(
                    p.getDouble("x"), p.getDouble("y"), p.getDouble("z"),
                    t.optDouble("yRot", 0.0), t.optInt("dimension", 0)
                )
            )
        } catch (_: Exception) {
        }
    }

    override fun onError(conn: WebSocket?, ex: Exception) {
        if (conn == null) onFail("error del servidor local: ${ex.message}")
    }
}
