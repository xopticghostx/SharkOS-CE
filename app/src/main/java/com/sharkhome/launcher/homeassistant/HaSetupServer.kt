package com.sharkhome.launcher.homeassistant

import android.util.Log
import com.sharkhome.launcher.settings.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

data class HaSetupState(
    val running: Boolean = false,
    val url: String? = null,
    val secondsLeft: Int = 0,
    val lastEvent: String? = null,
)

/**
 * Tiny temporary local HTTP server for pasting Home Assistant URLs, Long-Lived Access Token, and picking entities
 * from a phone or PC browser on the same Wi-Fi — avoiding typing long tokens on the car's touchscreen.
 * Automatically stops after [AUTO_STOP_SECONDS] seconds.
 */
class HaSetupServer(
    private val scope: CoroutineScope,
    private val prefs: Prefs,
    private val repo: HomeAssistantRepository,
) {
    private val _state = MutableStateFlow(HaSetupState())
    val state: StateFlow<HaSetupState> = _state

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var key = ""
    private var acceptJob: Job? = null
    private var timerJob: Job? = null

    fun start() {
        if (_state.value.running) {
            resetTimer()
            return
        }
        scope.launch(Dispatchers.IO) {
            val ss = bindPort()
            if (ss == null) {
                _state.value = HaSetupState(running = false, lastEvent = "Could not open local setup port")
                return@launch
            }
            serverSocket = ss
            val ip = findLanIp() ?: "127.0.0.1"
            // The server listens on every network interface (home Wi-Fi and the wireless Android Auto hotspot too), so the
            // link carries a random one-time key; requests without it are refused. That also stops a web page open on
            // a phone from posting a new Home Assistant address (and so collecting the saved token) behind the user's back.
            val bytes = ByteArray(5).also { java.security.SecureRandom().nextBytes(it) }
            key = bytes.joinToString("") { "%02x".format(it) }
            val url = "http://$ip:${ss.localPort}/?k=$key"
            Log.e(TAG, "HA local setup server started at $url")
            _state.value = HaSetupState(running = true, url = url, secondsLeft = AUTO_STOP_SECONDS, lastEvent = "Open this link on your phone or PC")
            resetTimer()
            acceptJob = scope.launch(Dispatchers.IO) {
                while (isActive && !ss.isClosed) {
                    try {
                        val client = ss.accept()
                        scope.launch(Dispatchers.IO) { handleClient(client) }
                    } catch (_: SocketException) {
                        break
                    } catch (t: Throwable) {
                        Log.e(TAG, "accept error: ${t.message}")
                    }
                }
            }
        }
    }

    fun stop(reason: String? = null) {
        timerJob?.cancel()
        acceptJob?.cancel()
        try { serverSocket?.close() } catch (_: Throwable) {}
        serverSocket = null
        _state.value = HaSetupState(running = false, url = null, secondsLeft = 0, lastEvent = reason)
        Log.e(TAG, "HA local setup server stopped${reason?.let { ": $it" } ?: ""}")
    }

    private fun resetTimer() {
        timerJob?.cancel()
        timerJob = scope.launch(Dispatchers.IO) {
            var left = AUTO_STOP_SECONDS
            while (isActive && left > 0 && serverSocket != null) {
                _state.value = _state.value.copy(secondsLeft = left)
                delay(1_000L)
                left--
            }
            if (serverSocket != null) stop("Auto-stopped after timeout")
        }
    }

    private fun bindPort(): ServerSocket? {
        for (port in 8765..8775) {
            try {
                return ServerSocket(port).apply { reuseAddress = true }
            } catch (_: Throwable) {}
        }
        return null
    }

    private fun findLanIp(): String? {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            // Prefer wlan* private IPv4 addresses, then any non-loopback IPv4.
            val candidates = mutableListOf<Pair<Int, String>>()
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        // Shark 6 uses wlan0 for home Wi-Fi and wlan1 (192.168.43.1) for the Wireless AA hotspot.
                        val prio = when {
                            name == "wlan0" -> 0
                            name.startsWith("wlan") && ip != "192.168.43.1" -> 1
                            name.startsWith("wlan") -> 2
                            name.startsWith("eth") -> 3
                            else -> 4
                        }
                        candidates.add(prio to ip)
                    }
                }
            }
            candidates.minByOrNull { it.first }?.second
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val input = BufferedInputStream(s.getInputStream())
            val headerBytes = readUntilHeaderEnd(input) ?: return
            val headerText = headerBytes.toString(Charsets.UTF_8)
            val lines = headerText.split("\r\n")
            if (lines.isEmpty()) return
            val parts = lines[0].split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')
            val given = parts[1].substringAfter('?', "").split('&').firstOrNull { it.startsWith("k=") }?.removePrefix("k=").orEmpty()
            if (key.isEmpty() || given != key) {
                writeResponse(s, 403, "text/plain", "Open the exact link shown on the car's screen")
                return
            }
            var contentLength = 0
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0 && lines[i].substring(0, idx).equals("Content-Length", true)) {
                    contentLength = lines[i].substring(idx + 1).trim().toIntOrNull() ?: 0
                }
            }
            val body = if (contentLength in 1..262_144) {
                val buf = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(buf, read, contentLength - read)
                    if (n <= 0) break
                    read += n
                }
                String(buf, 0, read, Charsets.UTF_8)
            } else ""

            resetTimer()

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    writeResponse(s, 200, "text/html; charset=utf-8", SETUP_HTML)
                }
                method == "GET" && path == "/api/config" -> {
                    val st = repo.status.value
                    val entities = JSONArray()
                    repo.entities.value.values
                        .sortedWith(compareBy<HaEntity> { !it.isControl }.thenBy { it.name.lowercase() })
                        .forEach { e ->
                            entities.put(
                                JSONObject()
                                    .put("id", e.entityId)
                                    .put("domain", e.domain)
                                    .put("name", e.name)
                                    .put("value", e.displayValue())
                                    .put("control", e.isControl),
                            )
                        }
                    val resp = JSONObject()
                        .put("localUrl", prefs.haLocalUrl)
                        .put("remoteUrl", prefs.haRemoteUrl)
                        .put("hasToken", prefs.haToken.isNotBlank())
                        .put("pollSeconds", prefs.haPollSeconds)
                        .put("selected", JSONArray(prefs.haDefaultEntities))
                        .put("connected", st.connected)
                        .put("endpoint", st.endpointLabel)
                        .put("error", st.error ?: JSONObject.NULL)
                        .put("entities", entities)
                    writeResponse(s, 200, "application/json; charset=utf-8", resp.toString())
                }
                method == "POST" && path == "/api/save" -> {
                    val req = runCatching { JSONObject(body) }.getOrNull()
                    if (req == null) {
                        writeResponse(s, 400, "application/json", """{"ok":false,"error":"Invalid JSON"}""")
                        return
                    }
                    val localUrl = req.optString("localUrl", "").trim()
                    val remoteUrl = req.optString("remoteUrl", "").trim()
                    val tokenInput = req.optString("token", "").trim()
                    val token = tokenInput.ifBlank { prefs.haToken }
                    val poll = req.optInt("pollSeconds", prefs.haPollSeconds).coerceIn(5, 300)
                    prefs.haLocalUrl = localUrl
                    prefs.haRemoteUrl = remoteUrl
                    if (tokenInput.isNotBlank()) prefs.haToken = tokenInput
                    prefs.haPollSeconds = poll

                    val test = repo.testConnection(localUrl, remoteUrl, token)
                    _state.value = _state.value.copy(
                        lastEvent = if (test.ok) "Connected via ${test.endpointLabel} (${test.entityCount} entities)" else "Saved (check connection: ${test.error})",
                    )
                    val resp = JSONObject()
                        .put("ok", test.ok)
                        .put("endpoint", test.endpointLabel)
                        .put("entityCount", test.entityCount)
                        .put("error", test.error ?: JSONObject.NULL)
                    writeResponse(s, 200, "application/json; charset=utf-8", resp.toString())
                }
                method == "POST" && path == "/api/entities" -> {
                    val req = runCatching { JSONObject(body) }.getOrNull()
                    val arr = req?.optJSONArray("selected")
                    if (arr == null) {
                        writeResponse(s, 400, "application/json", """{"ok":false,"error":"Missing selected array"}""")
                        return
                    }
                    val picked = (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf { id -> id.isNotBlank() } }
                    prefs.haDefaultEntities = picked
                    _state.value = _state.value.copy(lastEvent = "Saved ${picked.size} widget entities from phone")
                    writeResponse(s, 200, "application/json; charset=utf-8", JSONObject().put("ok", true).put("count", picked.size).toString())
                }
                else -> {
                    writeResponse(s, 404, "text/plain", "Not found")
                }
            }
        }
    }

    private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        var matched = 0
        val marker = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (out.size() < 16_384) {
            val b = input.read()
            if (b < 0) return if (out.size() > 0) out.toByteArray() else null
            out.write(b)
            matched = if (b.toByte() == marker[matched]) matched + 1 else if (b.toByte() == marker[0]) 1 else 0
            if (matched == 4) return out.toByteArray()
        }
        return out.toByteArray()
    }

    private fun writeResponse(socket: Socket, code: Int, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val statusText = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            else -> "Not Found"
        }
        val header = "HTTP/1.1 $code $statusText\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        val os = socket.getOutputStream()
        os.write(header.toByteArray(Charsets.UTF_8))
        os.write(bytes)
        os.flush()
    }

    companion object {
        private const val TAG = "SharkHA"
        private const val AUTO_STOP_SECONDS = 600

        private val SETUP_HTML = """
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>SharkOS-CE · Home Assistant Setup</title>
<style>
  :root{--bg:#0d1016;--card:#151a22;--panel:#1c232e;--ink:#f2f5f9;--muted:#93a0b4;--line:#263041;--accent:#2e7bff;--ok:#34c759;--err:#ff453a;}
  *{box-sizing:border-box}
  body{margin:0;background:var(--bg);color:var(--ink);font:15px/1.45 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;padding:18px}
  .wrap{max-width:560px;margin:0 auto;display:flex;flex-direction:column;gap:14px}
  .card{background:var(--card);border:1px solid var(--line);border-radius:6px;padding:18px;display:flex;flex-direction:column;gap:12px}
  h1{margin:0;font-size:20px;font-weight:600}
  h2{margin:0;font-size:16px;font-weight:600}
  .sub{color:var(--muted);font-size:13px;margin:0}
  label{display:flex;flex-direction:column;gap:5px;font-size:13px;color:var(--muted)}
  input,select{background:var(--panel);color:var(--ink);border:1px solid var(--line);border-radius:4px;padding:10px 12px;font:15px inherit;width:100%}
  input:focus,select:focus{outline:none;border-color:var(--accent)}
  .row{display:flex;gap:8px;align-items:center}
  button{background:var(--panel);color:var(--ink);border:1px solid var(--line);border-radius:4px;padding:10px 14px;font:14px/1.2 inherit;font-weight:500;cursor:pointer}
  button.primary{background:var(--accent);border-color:var(--accent);color:#fff}
  button.active{background:var(--accent);border-color:var(--accent);color:#fff}
  .status{font-size:13px;padding:10px 12px;border-radius:4px;background:var(--panel);border:1px solid var(--line)}
  .status.ok{border-color:var(--ok);color:var(--ok)}
  .status.err{border-color:var(--err);color:var(--err)}
  .list{max-height:360px;overflow:auto;display:flex;flex-direction:column;gap:6px}
  .item{display:flex;align-items:center;gap:10px;padding:9px 11px;border-radius:4px;background:var(--panel);cursor:pointer;border:1px solid transparent}
  .item.sel{border-color:var(--accent)}
  .item .meta{flex:1;min-width:0}
  .item .name{font-size:14px;font-weight:500;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
  .item .id{font-size:12px;color:var(--muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
  .item .val{font-size:13px;color:var(--muted);white-space:nowrap}
</style>
</head>
<body>
<div class="wrap">
  <div class="card">
    <h1>SharkOS-CE · Home Assistant</h1>
    <p class="sub">Temporary local setup page on your Shark 6. Paste your Home Assistant URL and Long-Lived Access Token below.</p>
    <label>Local URL (fast on home Wi-Fi)
      <input id="localUrl" type="url" placeholder="http://homeassistant.local:8123 or http://192.168.1.x:8123">
    </label>
    <label>Remote URL (Nabu Casa / Cloudflare / VPN, optional)
      <input id="remoteUrl" type="url" placeholder="https://xxxx.ui.nabu.casa">
    </label>
    <label>Long-Lived Access Token (Profile → Security in HA)
      <input id="token" type="password" placeholder="Paste token (leave blank to keep saved token)">
    </label>
    <label>Refresh interval
      <select id="poll">
        <option value="10">Every 10 seconds</option>
        <option value="20" selected>Every 20 seconds</option>
        <option value="30">Every 30 seconds</option>
        <option value="60">Every 60 seconds</option>
      </select>
    </label>
    <div class="row">
      <button class="primary" id="saveBtn" style="flex:1">Test &amp; Save</button>
    </div>
    <div id="status" class="status">Loading current settings…</div>
  </div>

  <div class="card" id="pickerCard" style="display:none">
    <div class="row">
      <h2 style="flex:1">Widget Sensors &amp; Controls</h2>
      <span class="sub" id="selCount">0 selected</span>
    </div>
    <div class="row">
      <input id="search" type="search" placeholder="Search sensors, lights, garage…" style="flex:1">
    </div>
    <div class="row">
      <button class="active" data-f="all">All</button>
      <button data-f="sensors">Sensors</button>
      <button data-f="controls">Controls</button>
      <button data-f="selected">Selected</button>
    </div>
    <div class="list" id="entityList"></div>
    <button class="primary" id="saveEntitiesBtn">Save Selected Entities to Car</button>
  </div>
</div>
<script>
let allEntities = [];
let selected = new Set();
let filter = 'all';

function setStatus(msg, cls) {
  const el = document.getElementById('status');
  el.textContent = msg;
  el.className = 'status' + (cls ? ' ' + cls : '');
}

async function loadConfig() {
  const r = await fetch('/api/config' + location.search);
  const d = await r.json();
  document.getElementById('localUrl').value = d.localUrl || '';
  document.getElementById('remoteUrl').value = d.remoteUrl || '';
  document.getElementById('poll').value = String(d.pollSeconds || 20);
  if (d.hasToken) document.getElementById('token').placeholder = 'Saved on car (paste new token to replace)';
  selected = new Set(d.selected || []);
  allEntities = d.entities || [];
  if (d.connected) {
    setStatus('Connected via ' + d.endpoint + ' · ' + allEntities.length + ' entities loaded', 'ok');
    document.getElementById('pickerCard').style.display = 'flex';
    renderList();
  } else if (d.error) {
    setStatus(d.error, 'err');
  } else {
    setStatus('Not connected yet. Enter URL + token and tap Test & Save.');
  }
}

function renderList() {
  const q = document.getElementById('search').value.trim().toLowerCase();
  const list = document.getElementById('entityList');
  list.innerHTML = '';
  document.getElementById('selCount').textContent = selected.size + ' selected';
  const filtered = allEntities.filter(e => {
    if (filter === 'sensors' && e.control) return false;
    if (filter === 'controls' && !e.control) return false;
    if (filter === 'selected' && !selected.has(e.id)) return false;
    if (q && !e.name.toLowerCase().includes(q) && !e.id.toLowerCase().includes(q)) return false;
    return true;
  }).slice(0, 120);
  for (const e of filtered) {
    const div = document.createElement('div');
    const isSel = selected.has(e.id);
    div.className = 'item' + (isSel ? ' sel' : '');
    div.innerHTML = '<input type="checkbox" ' + (isSel ? 'checked' : '') + ' style="width:18px;height:18px;margin:0">' +
      '<div class="meta"><div class="name"></div><div class="id"></div></div>' +
      '<div class="val"></div>';
    div.querySelector('.name').textContent = e.name;
    div.querySelector('.id').textContent = e.id;
    div.querySelector('.val').textContent = e.value;
    div.onclick = () => {
      if (selected.has(e.id)) selected.delete(e.id); else selected.add(e.id);
      renderList();
    };
    list.appendChild(div);
  }
}

document.querySelectorAll('[data-f]').forEach(btn => {
  btn.onclick = () => {
    filter = btn.dataset.f;
    document.querySelectorAll('[data-f]').forEach(b => b.classList.toggle('active', b === btn));
    renderList();
  };
});
document.getElementById('search').oninput = renderList;

document.getElementById('saveBtn').onclick = async () => {
  setStatus('Testing connection from car…');
  const r = await fetch('/api/save' + location.search, {
    method: 'POST',
    headers: {'Content-Type':'application/json'},
    body: JSON.stringify({
      localUrl: document.getElementById('localUrl').value,
      remoteUrl: document.getElementById('remoteUrl').value,
      token: document.getElementById('token').value,
      pollSeconds: Number(document.getElementById('poll').value),
    })
  });
  const d = await r.json();
  if (d.ok) {
    document.getElementById('token').value = '';
    await loadConfig();
  } else {
    setStatus('Saved, but connection failed: ' + (d.error || 'unknown error'), 'err');
  }
};

document.getElementById('saveEntitiesBtn').onclick = async () => {
  const r = await fetch('/api/entities' + location.search, {
    method: 'POST',
    headers: {'Content-Type':'application/json'},
    body: JSON.stringify({ selected: Array.from(selected) })
  });
  const d = await r.json();
  if (d.ok) setStatus('Saved ' + d.count + ' entities to your Shark 6 widget!', 'ok');
};

loadConfig();
</script>
</body>
</html>
""".trimIndent()
    }
}
