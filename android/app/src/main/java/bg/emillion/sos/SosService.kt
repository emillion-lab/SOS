package bg.emillion.sos

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Base64
import android.widget.Toast
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SosService : Service(), LocationListener {
    companion object {
        @Volatile var running = false
        @Volatile var connected = false // за екрана: „На линия" само ако наистина е
        private const val CH_RUN = "run"
        private const val CH_ALERT = "alert"
        private const val NOTIF_RUN = 1
        private const val NOTIF_MINE = 3
        private const val REC_MAX_MS = 20_000
        private const val CHOICE_SEC = 5
        private const val BEAT = "bg.emillion.sos.BEAT"
        private const val BEAT_MS = 9 * 60_000L
        private const val SNOW_CARD_MS = 20_000L
        private const val SPOT_NEAR_KM = 0.6
        private const val SPOT_TTL_MS = 2 * 3600_000L
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var overlay: Overlay
    private lateinit var nm: NotificationManager
    private var lm: LocationManager? = null

    private var ws: WebSocket? = null
    private var online = false
        set(v) { field = v; connected = v }
    private var stopped = false
    private var kicked = false
    private var backoff = 2000L
    private var registering = false

    private var lastLoc: Location? = null
    private var lastSent: Location? = null
    private var lastSentAt = 0L

    // ---------- чужди тревоги около мен ----------
    private val alerts = LinkedHashMap<String, JSONObject>()
    private val dismissed = HashSet<String>()
    private val addr = HashMap<String, Triple<String, Double, Double>>() // id -> (адрес, lat, lon)
    private var playWhenArrives: String? = null
    private var player: MediaPlayer? = null

    // ---------- места, където замерят коли, и избор след докосване ----------
    private val spots = LinkedHashMap<String, JSONObject>() // всички известни наоколо
    private val snows = LinkedHashMap<String, JSONObject>() // показват се в момента
    private val spotNear = HashSet<String>()                // вече предупредено отблизо
    private val cars = HashMap<String, Pair<Car, Bitmap>>() // колата на човека в беда
    private var choiceLeft = 0        // > 0: картата за избор е отворена и отброява

    // ---------- моята тревога ----------
    private var mineAttack = false
    private var mine = false          // сървърът я потвърди
    private var minePending = false   // пратена, чака потвърждение
    private var mineReached = 0
    private var mineExact = false
    private var mineHelpers = 0
    private var mineLastHelper = ""
    private var mineCaller = ""       // кой е взел телефона ми
    private var mineVoice = ""        // ред за гласа в картата
    private var did112 = false
    private var recorder: MediaRecorder? = null
    private var recStart = 0L
    private var pendingAudio: ByteArray? = null
    private var mineId = ""
    private var cancelLater = false   // спряна без връзка — сървърът още не знае
    private var lastRx = 0L           // кога сървърът се е обадил за последно

    // ---------- живот ----------
    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        Lang.load(this)
        nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH_RUN, tr("На линия", "Online"), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, tr("Някой наоколо има нужда от помощ", "Someone nearby needs help"), NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null) // звукът е наш и е тих
            enableVibration(false)
        })
        try {
            goForeground(tr("Свързване…", "Connecting…"))
        } catch (e: Exception) {
            running = false; if (Prefs.on(this)) BootReceiver.remind(this); stopSelf(); return
        }
        BootReceiver.clear(this)
        overlay = Overlay(this, onHold = ::onHold, onTap = ::onTap)
        overlay.showButton()
        startLocation()
        connect()
        main.postDelayed(tick, 60_000)
        main.postDelayed(remind, 20_000)
        val f = IntentFilter(BEAT)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(beat, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(beat, f)
        beatOn = true
        scheduleBeat()
        try { (getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager).registerDefaultNetworkCallback(netWatch); netOn = true } catch (_: Exception) {}
    }

    // ---------- пулс: буди заспалия телефон на ~9 мин и проверява дали връзката е жива ----------
    // Спящият телефон не праща нищо, операторът тихо затваря връзката и тревогите не стигат.
    private var netOn = false
    /** Мрежата се върна (тунел, гараж) → свързва се веднага, без да чака паузата между опитите. */
    private val netWatch = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { main.post { if (online) checkAlive(8_000L) else reconnectNow() } }
    }

    private var beatOn = false

    // докато набира, картата на чуждата тревога се маха от екрана за минута (известието остава)
    private var quietUntil = 0L
    private fun quiet() { quietUntil = SystemClock.elapsedRealtime() + 60_000L; refresh(); main.postDelayed({ refresh() }, 60_500L) }
    private fun isQuiet() = SystemClock.elapsedRealtime() < quietUntil
    private val beat = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            scheduleBeat()
            (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sos:beat").acquire(20_000L)
            if (online) { sendLoc(true); checkAlive(10_000L) } else reconnectNow()
        }
    }

    private fun beatIntent() = PendingIntent.getBroadcast(this, 7, Intent(BEAT).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun scheduleBeat() {
        try { (getSystemService(ALARM_SERVICE) as AlarmManager).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + BEAT_MS, beatIntent()) } catch (_: Exception) {}
    }

    /** Пита сървъра и ако не отговори навреме, се свързва наново. */
    private fun checkAlive(waitMs: Long) {
        val asked = SystemClock.elapsedRealtime()
        ws?.send("ping")
        main.postDelayed({ if (online && lastRx < asked) reconnectNow() }, waitMs)
    }

    private fun reconnectNow() {
        if (stopped || kicked) return
        online = false
        backoff = 2000L
        connect()
    }

    /** Микрофонът влиза в типа само ако е разрешен — иначе Android 14 хвърля SecurityException. */
    private fun goForeground(text: String) {
        if (Build.VERSION.SDK_INT >= 29) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (Build.VERSION.SDK_INT >= 30 && hasMic()) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            try { startForeground(NOTIF_RUN, runNotif(text), type) }
            catch (e: SecurityException) { // от фон микрофонът може да е забранен — по-добре без глас, отколкото без SOS
                startForeground(NOTIF_RUN, runNotif(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            }
        } else startForeground(NOTIF_RUN, runNotif(text))
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        try { goForeground(if (online) tr("На линия · Помощ ${Prefs.n(this)}", "Online · Help ${Prefs.n(this)}") else tr("Свързване…", "Connecting…")) } catch (_: Exception) {}
        if (::overlay.isInitialized) overlay.showButton() // ако разрешението е дадено след старта
        sendPrefs()
        return START_STICKY
    }

    override fun onDestroy() {
        stopped = true
        running = false
        online = false
        main.removeCallbacksAndMessages(null)
        stopRecording(send = false)
        player?.release(); player = null
        try { lm?.removeUpdates(this) } catch (_: Exception) {}
        ws?.close(1000, null)
        if (netOn) try { (getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(netWatch) } catch (_: Exception) {}
        if (beatOn) { try { unregisterReceiver(beat) } catch (_: Exception) {}; (getSystemService(ALARM_SERVICE) as AlarmManager).cancel(beatIntent()) }
        if (::overlay.isInitialized) overlay.removeAll()
        alerts.keys.forEach { nm.cancel(it.hashCode()) }
        nm.cancel(NOTIF_MINE)
        super.onDestroy()
    }

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // ---------- локация ----------
    private fun startLocation() {
        val m = getSystemService(LOCATION_SERVICE) as LocationManager
        lm = m
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (p in m.allProviders) { // и изключен: тръгва сам, когато включат локацията
                    m.requestLocationUpdates(p, 15_000L, 30f, this, Looper.getMainLooper())
                    m.getLastKnownLocation(p)?.let { if (lastLoc == null || it.time > lastLoc!!.time) lastLoc = it }
                }
            } catch (_: SecurityException) {}
        }
    }

    override fun onLocationChanged(l: Location) {
        val cur = lastLoc
        if (cur != null && l.provider == LocationManager.NETWORK_PROVIDER &&
            cur.provider == LocationManager.GPS_PROVIDER && l.time - cur.time < 60_000) return
        lastLoc = l
        sendLoc(false)
        warnNear()
        refresh()
    }

    @Deprecated("нужен за Android 8–10")
    override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
    override fun onProviderEnabled(p: String) {}
    override fun onProviderDisabled(p: String) {}

    private fun sendLoc(force: Boolean) {
        val l = lastLoc ?: return
        if (!online) return
        val prev = lastSent
        val now = System.currentTimeMillis()
        if (!force && prev != null && l.distanceTo(prev) < 100 && now - lastSentAt < 60_000) return
        if (send(JSONObject().put("t", "loc").put("lat", l.latitude).put("lon", l.longitude))) {
            lastSent = l; lastSentAt = now
        }
    }

    // паркиран телефон не мърда — пак трябва да се обади, иначе изпада от радиуса
    private val tick = object : Runnable {
        override fun run() { sendLoc(false); main.postDelayed(this, 60_000) }
    }

    // ---------- връзка ----------
    private fun connect() {
        val token = Prefs.token(this)
        if (token == null) { register(); return }
        main.removeCallbacks(retry)
        ws?.cancel() // само една жива връзка; старата вече не се слуша
        val req = Request.Builder().url(Net.wsUrl + token).build()
        ws = Net.http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) = main.post {
                if (w !== ws) return@post
                online = true; backoff = 2000L; lastRx = SystemClock.elapsedRealtime()
                status(tr("На линия · Помощ ${Prefs.n(this@SosService)}", "Online · Help ${Prefs.n(this@SosService)}"))
                sendPrefs()
                sendLoc(true)
            }.let { }

            override fun onMessage(w: WebSocket, text: String) = main.post {
                if (w !== ws) return@post
                lastRx = SystemClock.elapsedRealtime()
                if (text != "pong") try { handle(JSONObject(text)) } catch (_: Exception) {}
            }.let { }

            // OkHttp не вика onClosed, докато и ние не затворим
            override fun onClosing(w: WebSocket, code: Int, reason: String) { w.close(1000, null) }
            override fun onClosed(w: WebSocket, code: Int, reason: String) = main.post { if (w === ws) lost() }.let { }

            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) = main.post {
                if (w !== ws) return@post
                if (r?.code == 401) { Prefs.clearSession(this@SosService); online = false; main.postDelayed({ register() }, backoff) }
                else lost()
            }.let { }
        })
    }

    /** Без регистрация: сървърът дава номер по ид на устройството. */
    private fun register() {
        if (registering || stopped || kicked) return
        registering = true
        status(tr("Свързване…", "Connecting…"))
        Thread {
            try {
                val j = Net.register(Prefs.device(this))
                Prefs.saveSession(this, j.getString("token"), j.getInt("n"))
                main.post { registering = false; connect() }
            } catch (e: HttpError) {
                main.post {
                    registering = false
                    if (e.code == 403) out(e.message ?: tr("Устройството е спряно", "This device is blocked")) else lost()
                }
            } catch (_: Exception) {
                main.post { registering = false; lost() }
            }
        }.start()
    }

    private fun lost() {
        online = false
        if (stopped || kicked) return
        status(tr("Няма връзка — опитвам отново…", "No connection — retrying…"))
        main.removeCallbacks(retry)
        main.postDelayed(retry, backoff)
        // в беда не се чака: опитва се на 2 сек
        backoff = if (mine || minePending) 2000L else (backoff * 2).coerceAtMost(60_000L)
        refresh()
    }

    private val retry = Runnable { if (!stopped && !kicked && !online) connect() }

    private fun send(o: JSONObject): Boolean = online && (ws?.send(o.toString()) == true)
    private fun sendPrefs() { send(JSONObject().put("t", "prefs").put("receive", Prefs.receive(this)).put("lang", Lang.code)) }

    // ---------- съобщения от сървъра ----------
    private fun handle(m: JSONObject) {
        when (m.optString("t")) {
            "hello" -> {
                if (!m.has("alarms")) return
                fun ids(k: String) = m.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                val live = ids("alarms")
                alerts.keys.filter { it !in live }.forEach { dropAlert(it) }
                val sp = ids("spots")
                spots.keys.retainAll(sp); snows.keys.retainAll(sp)
                val id = m.optString("mine")
                when {
                    cancelLater -> { if (id.isNotEmpty()) send(JSONObject().put("t", "cancel")); cancelLater = false }
                    minePending -> sendSos()
                    mine && id.isEmpty() -> { clearMine(); toast(tr("Тревогата ти приключи", "Your alarm has ended")) }
                    id.isNotEmpty() -> { // услугата е рестартирана по време на моя тревога, или връзката се върна
                        if (!mine) mineReached = -1 // не знаем до колко е стигнала
                        mine = true; mineId = id; mineExact = m.optBoolean("exact"); mineAttack = m.optString("kind") == "attack"; mineHelpers = m.optInt("helpers")
                        overlay.setAlarm(true, mineHelpers)
                        pendingAudio?.let { pendingAudio = null; sendAudio(it) }
                    }
                }
                refresh()
            }
            "phone" -> {
                try {
                    startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + m.getString("phone"))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    quiet()
                    toast(tr("Телефонът му ще звънне. Ако се крие, звукът може да го издаде.", "Their phone will ring. If they are hiding, the sound may give them away."))
                } catch (_: Exception) {}
            }
            "phoneTaken" -> { mineCaller = tr("📞 Помощ ${m.optInt("n")} ще ти се обади", "📞 Help ${m.optInt("n")} will call you"); refresh() }
            "alert" -> {
                val id = m.getString("id")
                val isNew = !alerts.containsKey(id)
                val old = alerts[id]
                alerts[id] = m
                if (id !in cars) m.optJSONObject("car")?.let { c ->
                    CarArt.parse(c.optString("id"), c.optInt("year"), c.optString("color"))?.let { cars[id] = it to carBitmap(it, 480) }
                }
                lookupAddress(id, m.optDouble("lat"), m.optDouble("lon"))
                // скрита обикновена тревога, която става нападение, се показва пак
                val worse = !isNew && old != null && !isAttack(old) && isAttack(m)
                if (worse) dismissed.remove(id)
                if (id in dismissed) return
                if (isNew || worse) { quietUntil = 0L; beep(); buzz() }
                else if (old != null && !old.optBoolean("audio") && m.optBoolean("audio")) beep()
                notifyAlert(m)
                refresh()
            }
            "cancel" -> {
                val id = m.getString("id")
                dropAlert(id)
                if (mine && id == mineId) { // изтекла след 30 мин или спряна от сървъра
                    clearMine()
                    if (m.optString("reason") == "expired") toast(tr("Тревогата изтече след 30 мин. Ако още си в беда, пусни нова.", "The alarm expired after 30 min. If you still need help, send a new one."))
                }
                refresh()
            }
            "snow" -> {
                val id = m.getString("id")
                val isNew = spots.put(id, m) == null
                if (id in dismissed) return
                if (snows.containsKey(id)) snows[id] = m
                if (isNew) { if (distanceKm(m) < SPOT_NEAR_KM) spotNear.add(id); showSpot(id) } else refresh()
            }
            "snowGone" -> { val id = m.getString("id"); spots.remove(id); snows.remove(id); refresh() }
            "snowSaved" -> toast(
                if (m.optBoolean("merged")) tr("❄ Мястото вече е отбелязано — потвърди го", "❄ Already marked — you confirmed it")
                else tr("❄ Предупредени наоколо: ${m.optInt("reached")}", "❄ Warned nearby: ${m.optInt("reached")}"))
            "kindSet" -> { mineAttack = true; refresh() }
            "audio" -> {
                val id = m.getString("id")
                val f = File(cacheDir, "in_$id.m4a")
                f.writeBytes(Base64.decode(m.getString("b64"), Base64.DEFAULT))
                if (playWhenArrives == id) { playWhenArrives = null; play(f) }
            }
            "sent" -> {
                mine = true; minePending = false; mineId = m.optString("id")
                mineReached = m.optInt("reached")
                mineExact = m.optBoolean("exact")
                mineAttack = m.optString("kind") == "attack"
                overlay.setAlarm(true)
                pendingAudio?.let { pendingAudio = null; sendAudio(it) }
                if (recorder == null && pendingAudio == null && mineVoice != tr("🎙 Изпраща гласа…", "🎙 Sending voice…")) after112() // без глас — 112 веднага
                refresh()
            }
            "exactSet" -> { mineExact = m.optBoolean("on"); refresh() }
            "audioSaved" -> { mineVoice = tr("🎙 Гласът е изпратен", "🎙 Voice sent"); after112(); refresh() }
            "ack" -> {
                mineHelpers = m.optInt("count")
                val km = if (m.isNull("km")) "" else tr(" · ${m.optDouble("km")} км", " · ${m.optDouble("km")} km")
                mineLastHelper = tr("Помощ ${m.optInt("n")}$km", "Help ${m.optInt("n")}$km")
                overlay.setAlarm(true, mineHelpers)
                buzz()
                refresh()
            }
            "cancelled" -> clearMine()
            "muted" -> {
                clearMine()
                val t = SimpleDateFormat("HH:mm", Locale("bg")).format(Date(m.optLong("until")))
                toast(tr("Тревогите от този телефон са спрени до $t — няколко души ги отбелязаха като фалшиви.", "Alarms from this phone are paused until $t — several people marked them as false."))
            }
            "falseNoted" -> toast(tr("Отбелязано като фалшива тревога", "Marked as a false alarm"))
            "error" -> {
                if (minePending) { minePending = false; overlay.setAlarm(false); stopRecording(send = false); nm.cancel(NOTIF_MINE); refresh() }
                toast(m.optString("msg"))
            }
            "kicked" -> out(m.optString("why", tr("Излязъл си", "You are signed out")))
        }
    }

    private fun dropAlert(id: String) {
        alerts.remove(id); dismissed.remove(id); addr.remove(id); cars.remove(id)
        nm.cancel(id.hashCode())
        File(cacheDir, "in_$id.m4a").delete()
    }

    private fun out(why: String) {
        kicked = true
        Prefs.clearSession(this)
        nm.notify(2, Notification.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("SOS")
            .setContentText(why)
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build())
        stopSelf()
    }

    // ---------- моята тревога ----------
    /** Едно докосване: избор, а без избор SOS тръгва сам — човек в беда може да няма време за втори натиск. */
    private fun onTap() {
        if (mine || minePending) { toast(tr("За спиране задръж бутона 2 сек", "Hold the button 2 sec to stop")); return }
        if (choiceLeft > 0) return
        choiceLeft = CHOICE_SEC
        vibrateOnce()
        refresh()
        main.postDelayed(choiceTick, 1000)
    }

    private val choiceTick = object : Runnable {
        override fun run() {
            if (choiceLeft <= 0) return
            choiceLeft--
            if (choiceLeft == 0) startAlarm(false) else { refresh(); main.postDelayed(this, 1000) }
        }
    }

    private fun closeChoice() { choiceLeft = 0; main.removeCallbacks(choiceTick) }

    private fun showChoice() {
        overlay.hideBorder()
        overlay.showCard(
            tr("SOS тръгва след $choiceLeft", "SOS goes out in $choiceLeft"),
            tr("Избери какво става или изчакай", "Choose what is happening, or wait"),
            listOf(
                listOf(Btn(tr("🆘 Нападнаха ме", "🆘 I was attacked"), Overlay.RED) { startAlarm(true) }),
                listOf(Btn(tr("❄ Замерят коли", "❄ Cars pelted"), Overlay.BLUE) { reportSnow() }),
                listOf(Btn(tr("✕ Отказ", "✕ Cancel"), Overlay.GLASS) { closeChoice(); refresh() }),
            ),
            bg = 0xF0212121.toInt(),
        )
    }

    private fun reportSnow() {
        closeChoice()
        val l = lastLoc
        if (l == null) toast(tr("Още няма GPS позиция", "No GPS position yet"))
        else if (!send(JSONObject().put("t", "snow").put("lat", l.latitude).put("lon", l.longitude)))
            toast(tr("Няма връзка — не е пратено", "No connection — not sent"))
        refresh()
    }

    private fun hideSnow(id: String) { snows.remove(id); dismissed.add(id); refresh() }

    /** Картата стои 20 сек; скрита сама, се показва още веднъж, когато наближиш мястото. */
    private fun showSpot(id: String) {
        val s = spots[id] ?: return
        snows[id] = s
        softBeep()
        main.postDelayed({ if (snows.remove(id) != null) refresh() }, SNOW_CARD_MS)
        refresh()
    }

    private fun warnNear() {
        val old = System.currentTimeMillis() - SPOT_TTL_MS
        spots.values.removeAll { it.optLong("ts") < old }
        for ((id, s) in spots) {
            if (id !in dismissed && id !in spotNear && distanceKm(s) < SPOT_NEAR_KM) { spotNear.add(id); showSpot(id) }
        }
    }

    private fun onHold() {
        if (mine || minePending) { cancelMine(); return }
        startAlarm(false)
    }

    private fun startAlarm(attack: Boolean) {
        closeChoice()
        if (mine || minePending) return
        val l = lastLoc
        if (l == null) {
            toast(tr("Още няма GPS позиция. Звънни на 112.", "No GPS position yet. Call 112."))
            dial112()
            refresh()
            return
        }
        did112 = false; mineVoice = ""; mineHelpers = 0; mineLastHelper = ""; mineReached = 0; mineCaller = ""; cancelLater = false
        mineExact = Prefs.exact(this)
        mineAttack = attack
        minePending = true
        overlay.setAlarm(true)
        vibrateOnce()
        if (online) sendSos()
        else { // не се отказва: тръгва щом се върне връзката, а дотогава — 112
            toast(tr("Няма връзка! Звънни на 112. SOS ще тръгне сам, щом се върне.", "No connection! Call 112. SOS will go out by itself when it is back."))
            did112 = true
            dial112()
            reconnectNow()
        }
        // чак след пращането: микрофонът тръгва бавно и не бива да бави тревогата
        if (hasMic()) startRecording() else mineVoice = tr("🎙 Няма разрешение за микрофон", "🎙 No microphone permission")
        main.removeCallbacks(pendingCheck)
        main.postDelayed(pendingCheck, 6_000)
        refresh()
    }

    /** Сървърът не е потвърдил — връзката може да е мъртва, без телефонът да знае. */
    private val pendingCheck = object : Runnable {
        override fun run() {
            if (!minePending) return
            toast(tr("Тревогата още не е стигнала. Звънни на 112.", "The alarm has not got through yet. Call 112."))
            reconnectNow()
            main.postDelayed(this, 10_000)
        }
    }

    private fun cancelMine() {
        if (!send(JSONObject().put("t", "cancel"))) cancelLater = true
        clearMine()
    }

    private fun sendSos() {
        val l = lastLoc ?: return
        send(JSONObject().put("t", "sos").put("lat", l.latitude).put("lon", l.longitude).put("exact", mineExact).put("kind", if (mineAttack) "attack" else "help").apply {
            Prefs.phone(this@SosService)?.let { put("phone", it) }
            Prefs.car(this@SosService)?.let { put("car", JSONObject().put("id", CarArt.idOf(it.model)).put("year", it.year).put("color", it.color.id)) }
        })
    }

    private fun clearMine() {
        stopRecording(send = false)
        mine = false; minePending = false; pendingAudio = null
        nm.cancel(NOTIF_MINE)
        overlay.setAlarm(false)
        refresh()
    }

    private fun after112() {
        if (did112 || !Prefs.call112(this)) return
        did112 = true
        dial112()
    }

    private fun dial112() {
        try { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:112")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    // ---------- запис на глас ----------
    private fun startRecording() {
        stopRecording(send = false)
        val f = File(cacheDir, "out.m4a")
        try {
            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(22050)
            r.setAudioEncodingBitRate(32000)
            r.setMaxDuration(REC_MAX_MS)
            r.setOutputFile(f.absolutePath)
            r.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) main.post { stopRecording(send = true) }
            }
            r.prepare()
            r.start()
            recorder = r
            recStart = System.currentTimeMillis()
            main.post(recTick)
        } catch (e: Exception) {
            recorder = null
            mineVoice = tr("🎙 Записът не тръгна", "🎙 Recording failed to start")
        }
    }

    private val recTick = object : Runnable {
        override fun run() {
            if (recorder == null) return
            refresh()
            main.postDelayed(this, 1000)
        }
    }

    private fun stopRecording(send: Boolean) {
        val r = recorder ?: return
        recorder = null
        main.removeCallbacks(recTick)
        val ok = try { r.stop(); true } catch (_: Exception) { false } // stop() хвърля, ако записът е твърде къс
        try { r.release() } catch (_: Exception) {}
        if (!send) return
        val f = File(cacheDir, "out.m4a")
        if (!ok || !f.exists() || f.length() == 0L) { mineVoice = tr("🎙 Записът е празен", "🎙 The recording is empty"); after112(); refresh(); return }
        val bytes = f.readBytes()
        f.delete()
        mineVoice = tr("🎙 Изпраща гласа…", "🎙 Sending voice…")
        if (mine) sendAudio(bytes) else pendingAudio = bytes
        refresh()
    }

    private fun sendAudio(bytes: ByteArray) {
        val ok = send(JSONObject().put("t", "audio").put("mime", "audio/mp4").put("b64", Base64.encodeToString(bytes, Base64.NO_WRAP)))
        if (!ok) { pendingAudio = bytes; mineVoice = tr("🎙 Гласът чака връзка", "🎙 Voice is waiting for a connection"); after112() }
    }

    // ---------- чужда тревога: действия ----------
    private fun onAlertAction(id: String, what: String) {
        val a = alerts[id] ?: return
        val lat = a.optDouble("lat"); val lon = a.optDouble("lon")
        when (what) {
            "listen" -> {
                val f = File(cacheDir, "in_$id.m4a")
                if (f.exists()) play(f) else { playWhenArrives = id; send(JSONObject().put("t", "getaudio").put("id", id)); toast(tr("Зарежда гласа…", "Loading voice…")) }
            }
            "map" -> open(mapUri(lat, lon))
            "waze", "gmaps" -> {
                send(JSONObject().put("t", "ack").put("id", id)) // подателят вижда, че идваш
                dismiss(id)
                if (what == "waze") open(wazeUri(lat, lon))
                else if (!open(Uri.parse("google.navigation:q=$lat,$lon"))) open(gmapsDirUri(lat, lon))
            }
            "call" -> if (!send(JSONObject().put("t", "getphone").put("id", id))) toast(tr("Няма връзка", "No connection"))
            "false" -> { send(JSONObject().put("t", "false").put("id", id)); dismiss(id) }
            "dismiss" -> dismiss(id)
        }
    }

    private fun dismiss(id: String) {
        dismissed.add(id)
        nm.cancel(id.hashCode())
        refresh()
    }

    private fun play(f: File) {
        try {
            player?.release()
            player = MediaPlayer().apply {
                setDataSource(f.absolutePath)
                setOnCompletionListener { it.release(); if (player === it) player = null }
                prepare()
                start()
            }
        } catch (_: Exception) { toast(tr("Гласът не може да се пусне", "Voice cannot be played")) }
    }

    private fun mapUri(lat: Double, lon: Double) = Uri.parse("https://www.google.com/maps/search/?api=1&query=$lat,$lon")
    private fun wazeUri(lat: Double, lon: Double) = Uri.parse("https://waze.com/ul?ll=$lat,$lon&navigate=yes")
    private fun gmapsDirUri(lat: Double, lon: Double) =
        Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$lat,$lon&travelmode=driving")

    private fun open(u: Uri): Boolean = try {
        startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (_: Exception) { false }

    // ---------- показване ----------
    private fun active() = alerts.values.filter { it.getString("id") !in dismissed }

    private fun refresh() {
        if (!::overlay.isInitialized) return
        if (mine || minePending) { showMine(); return } // в беда съм — моята карта е по-важна
        if (choiceLeft > 0) { showChoice(); return }
        if (isQuiet()) { overlay.hideCard(); overlay.hideBorder(); return }
        val list = active()
        if (list.isEmpty()) {
            if (snows.isNotEmpty()) { overlay.hideBorder(); showSnow(); return }
            overlay.hideCard(); overlay.hideBorder(); return }
        val a = list.minByOrNull { distanceKm(it) } ?: return
        val id = a.getString("id")
        overlay.showBorder()
        val more = if (list.size > 1) "  (+${list.size - 1})" else ""
        val rows = mutableListOf<List<Btn>>()
        val first = mutableListOf<Btn>()
        if (a.optBoolean("audio")) first.add(Btn(tr("▶ Чуй", "▶ Listen"), Overlay.BLUE) { onAlertAction(id, "listen") })
        first.add(Btn(tr("📍 Карта", "📍 Map"), Overlay.GLASS) { onAlertAction(id, "map") })
        rows.add(first)
        rows.add(listOf(
            Btn("Waze", Overlay.WAZE) { onAlertAction(id, "waze") },
            Btn("Google Maps", Overlay.GREEN) { onAlertAction(id, "gmaps") },
        ))
        val attack = isAttack(a)
        val phones = mutableListOf<Btn>()
        if (a.optBoolean("phone")) phones.add(Btn(tr("📞 Обади му се", "📞 Call them"), Overlay.BLUE) { onAlertAction(id, "call") })
        if (attack) phones.add(Btn("📞 112", Overlay.GREEN) { dial112(); quiet() })
        if (phones.isNotEmpty()) rows.add(phones)
        rows.add(listOf(
            Btn(tr("⚠ Фалшива", "⚠ False"), Overlay.DARK) { onAlertAction(id, "false") },
            Btn(tr("✕ Скрий", "✕ Hide"), Overlay.GLASS) { onAlertAction(id, "dismiss") },
        ))
        val n = a.optInt("n")
        if (attack) {
            overlay.showCard(tr("🆘 НАПАДНАТ · Помощ $n$more", "🆘 ATTACKED · Help $n$more"),
                info(a) + "\n" + tr("Звънни на 112. Не отивай сам.", "Call 112. Do not go alone."), rows, picture = cars[id]?.second)
        } else overlay.showCard(tr("SOS · Помощ $n$more", "SOS · Help $n$more"), info(a), rows, picture = cars[id]?.second)
    }

    private fun isAttack(a: JSONObject) = a.optString("kind") == "attack"

    /** Място, където замерят коли: синя карта, без рамка. Заобикаляне, не преследване — замерящите често са деца. */
    private fun showSnow() {
        val s = snows.values.minByOrNull { distanceKm(it) } ?: return
        val id = s.getString("id")
        val km = String.format(Locale.US, "%.1f", distanceKm(s))
        val mins = ((System.currentTimeMillis() - s.optLong("ts")) / 60_000).coerceAtLeast(0)
        val yes = s.optInt("yes")
        val conf = if (yes > 0) tr(" · потвърдена от $yes", " · confirmed by $yes") else ""
        fun vote(there: Boolean) { send(JSONObject().put("t", "snowVote").put("id", id).put("there", there)); hideSnow(id) }
        overlay.showCard(tr("❄ Замерят коли · $km км", "❄ Cars pelted · $km km"), tr("преди $mins мин$conf\nЗаобиколи. Не спирай и не гони никого.", "$mins min ago$conf\nGo around. Do not stop or chase anyone."), listOf(
            listOf(
                Btn(tr("Още замерят", "Still going"), Overlay.GLASS) { vote(true) },
                Btn(tr("Вече няма", "It is over"), Overlay.GLASS) { vote(false) },
            ),
            listOf(
                Btn(tr("📍 Карта", "📍 Map"), Overlay.GLASS) { open(mapUri(s.optDouble("lat"), s.optDouble("lon"))) },
                Btn(tr("✕ Скрий", "✕ Hide"), Overlay.GLASS) { hideSnow(id) },
            ),
        ), bg = 0xF01565C0.toInt())
    }

    private fun showMine() {
        notifyMine()
        val what = if (mineAttack) tr("Нападнат", "Attacked") else tr("Тревога", "Alarm")
        val head = if (mine && mineReached < 0) tr("🔴 $what · активна", "🔴 $what · active") else if (mine) tr("🔴 $what · стигна до $mineReached", "🔴 $what · reached $mineReached") else if (online) tr("🔴 Изпраща тревогата…", "🔴 Sending the alarm…") else tr("🔴 Няма връзка — опитва пак…", "🔴 No connection — trying again…")
        val voice = recorder?.let {
            val s = ((System.currentTimeMillis() - recStart) / 1000).coerceAtMost(20)
            tr("🎙 Записва… $s / 20 сек — говори", "🎙 Recording… $s / 20 sec — speak")
        } ?: mineVoice
        val where = if (mineExact) tr("📍 Виждат: точното място", "📍 They see: exact location") else tr("📍 Виждат: само района (~300 м)", "📍 They see: area only (~300 m)")
        val help = if (mineHelpers > 0) tr("🙋 Идват: $mineHelpers · последно $mineLastHelper", "🙋 Coming: $mineHelpers · latest $mineLastHelper") else tr("🙋 Още никой не е тръгнал", "🙋 Nobody is on the way yet")
        val info = listOf(voice, where, help, mineCaller).filter { it.isNotBlank() }.joinToString("\n")
        val rows = mutableListOf<List<Btn>>()
        val r1 = mutableListOf<Btn>()
        if (recorder != null) r1.add(Btn(tr("⏹ Прати гласа", "⏹ Send voice"), Overlay.BLUE) { stopRecording(send = true) })
        else if (hasMic()) r1.add(Btn(tr("🎙 Нов запис", "🎙 New recording"), Overlay.GLASS) { if (mine || minePending) startRecording(); refresh() })
        else r1.add(Btn(tr("🎙 Разреши микрофон", "🎙 Allow microphone"), Overlay.BLUE) { openAppForMic() })
        r1.add(Btn(if (mineExact) tr("📍 Само района", "📍 Area only") else tr("📍 Покажи точно", "📍 Show exact"), Overlay.GLASS) {
            send(JSONObject().put("t", "exact").put("on", !mineExact))
        })
        rows.add(r1)
        if (mine && !mineAttack) rows.add(listOf(Btn(tr("🆘 Нападнаха ме", "🆘 I was attacked"), Overlay.RED) { send(JSONObject().put("t", "kind").put("kind", "attack")) }))
        rows.add(listOf(
            Btn("📞 112", Overlay.GREEN) { dial112() },
            Btn(tr("✕ Спри тревогата", "✕ Stop the alarm"), Overlay.DARK) { cancelMine() },
        ))
        overlay.hideBorder() // рамката не се показва на този в беда — да не го издава
        overlay.showCard(head, info, rows, bg = 0xF0212121.toInt())
    }

    private fun distanceKm(a: JSONObject): Double {
        val l = lastLoc ?: return a.optDouble("km", 99.0)
        val r = FloatArray(1)
        Location.distanceBetween(l.latitude, l.longitude, a.optDouble("lat"), a.optDouble("lon"), r)
        return r[0] / 1000.0
    }

    private fun info(a: JSONObject): String {
        val id = a.getString("id")
        val exact = a.optBoolean("exact")
        val km = String.format(Locale.US, "%.1f", distanceKm(a))
        val mins = ((System.currentTimeMillis() - a.optLong("ts")) / 60_000).coerceAtLeast(0)
        val street = addr[id]?.first?.takeIf { it.isNotBlank() }
        val where = if (exact) (street ?: tr("точно място", "exact location")) else tr("район ~300 м", "area ~300 m") + (street?.let { tr(" около $it", " near $it") } ?: "")
        val helpers = a.optInt("helpers")
        val h = if (helpers > 0) tr(" · идват $helpers", " · $helpers coming") else ""
        val voice = if (a.optBoolean("audio")) tr("🎙 има гласово съобщение\n", "🎙 has a voice message\n") else ""
        val car = cars[id]?.first?.let { "🚗 " + it.label(Lang.bg) + "\n" } ?: ""
        return "$voice$car$where\n" + tr("$km км · преди $mins мин$h", "$km km · $mins min ago$h")
    }

    /** Улица по координатите. Пак се търси, ако точката се е преместила над 150 м. */
    private fun lookupAddress(id: String, lat: Double, lon: Double) {
        val prev = addr[id]
        if (prev != null) {
            val r = FloatArray(1)
            Location.distanceBetween(prev.second, prev.third, lat, lon, r)
            if (r[0] < 150) return
        }
        addr[id] = Triple(prev?.first ?: "", lat, lon)
        if (!Geocoder.isPresent()) return
        Thread {
            val text = try {
                @Suppress("DEPRECATION")
                val a = Geocoder(this, Locale(Lang.code)).getFromLocation(lat, lon, 1)?.firstOrNull()
                if (a == null) "" else listOfNotNull(
                    a.thoroughfare?.let { s -> if (a.subThoroughfare != null) "$s ${a.subThoroughfare}" else s },
                    a.subLocality ?: a.locality,
                ).joinToString(", ").ifBlank { a.getAddressLine(0) ?: "" }
            } catch (_: Exception) { "" }
            main.post {
                if (alerts.containsKey(id) && text.isNotBlank()) {
                    addr[id] = Triple(text, lat, lon)
                    alerts[id]?.let { if (it.getString("id") !in dismissed) notifyAlert(it) }
                    refresh()
                }
            }
        }.start()
    }

    private fun notifyAlert(a: JSONObject) {
        val id = a.getString("id")
        val lat = a.optDouble("lat"); val lon = a.optDouble("lon")
        fun pi(u: Uri, code: Int) = PendingIntent.getActivity(
            this, id.hashCode() * 4 + code, Intent(Intent.ACTION_VIEW, u),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = info(a)
        nm.notify(id.hashCode(), Notification.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (isAttack(a)) tr("🆘 Помощ ${a.optInt("n")} е нападнат — звънни на 112", "🆘 Help ${a.optInt("n")} was attacked — call 112")
                else tr("SOS · Помощ ${a.optInt("n")} има нужда от помощ", "SOS · Help ${a.optInt("n")} needs help"))
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentText(text.replace('\n', ' '))
            .setContentIntent(pi(mapUri(lat, lon), 0))
            .addAction(Notification.Action.Builder(null, "Waze", pi(wazeUri(lat, lon), 1)).build())
            .addAction(Notification.Action.Builder(null, "Google Maps", pi(gmapsDirUri(lat, lon), 2)).build())
            .setCategory(Notification.CATEGORY_ALARM)
            .apply { cars[id]?.let { setLargeIcon(it.second) } }
            .setColor(0xFFD32F2F.toInt())
            .setOnlyAlertOnce(true)
            .build())
    }

    private fun status(s: String) = nm.notify(NOTIF_RUN, runNotif(s))

    private fun runNotif(s: String): Notification = Notification.Builder(this, CH_RUN)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle("SOS")
        .setContentText(s)
        .setOngoing(true)
        .setContentIntent(openApp())
        .build()

    private fun openApp() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun openAppForMic() {
        toast(tr("Разреши „Микрофон“ — приложението ще се рестартира само", "Allow “Microphone” — the app will restart by itself"))
        try { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    /** Известие и при този, който е пуснал тревогата — потвърждение, че е тръгнала. */
    private fun notifyMine() {
        if (!mine && !minePending) { nm.cancel(NOTIF_MINE); return }
        val head = if (mine && mineReached < 0) tr("Тревогата е активна", "Alarm is active") else if (mine) tr("Тревогата е пусната · стигна до $mineReached", "Alarm sent · reached $mineReached") else tr("Изпраща тревогата…", "Sending the alarm…")
        val sub = if (mineHelpers > 0) tr("Идват: $mineHelpers · последно $mineLastHelper", "Coming: $mineHelpers · latest $mineLastHelper") else tr("Още никой не е тръгнал", "Nobody is on the way yet")
        nm.notify(NOTIF_MINE, Notification.Builder(this, CH_RUN)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("🔴 $head")
            .setContentText(sub)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .build())
    }

    // ---------- звук и вибрация: тихо, за да не плаши околните ----------
    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 45)
            for (i in 0 until 3) main.postDelayed({ tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 250) }, i * 450L)
            main.postDelayed({ tg.release() }, 1600)
        } catch (_: Exception) {}
    }

    /** Едно писукане — за снежна точка. */
    private fun softBeep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 45)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 200)
            main.postDelayed({ tg.release() }, 500)
        } catch (_: Exception) {}
    }

    private fun vibrator() = getSystemService(VIBRATOR_SERVICE) as Vibrator

    private fun buzz() {
        try { vibrator().vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300, 150, 300), -1)) } catch (_: Exception) {}
    }

    /** Едно кратко потрепване за този в беда — потвърждение, без да го издава. */
    private fun vibrateOnce() {
        try { vibrator().vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE)) } catch (_: Exception) {}
    }

    // напомня с кратко писукане, докато не реагираш на чуждата тревога
    private val remind = object : Runnable {
        override fun run() {
            if (!mine && !minePending && !isQuiet() && active().isNotEmpty()) { beep(); refresh() }
            main.postDelayed(this, 20_000)
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
