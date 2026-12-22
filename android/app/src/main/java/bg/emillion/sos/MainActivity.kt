package bg.emillion.sos

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Calendar

class MainActivity : Activity() {
    private lateinit var root: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Lang.load(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(20)
            setPadding(p, p, p, p)
        }
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        askAllOnce()
        // включен, но спрян от рестарт или обновяване → тръгва пак; вече върви → показва бутона, ако току-що е разрешен
        if (SosService.running || (Prefs.on(this) && has(Manifest.permission.ACCESS_FINE_LOCATION))) startForegroundService(Intent(this, SosService::class.java))
        render()
        root.removeCallbacks(watch)
        root.postDelayed(watch, 1000)
    }

    /** При първо отваряне иска наведнъж всички права, вкл. микрофона — без него няма гласово съобщение. */
    private fun askAllOnce() {
        val sp = getSharedPreferences("sos", MODE_PRIVATE)
        if (sp.getBoolean("askedAll", false)) return
        sp.edit().putBoolean("askedAll", true).apply()
        askMissing()
    }

    private fun askMissing() {
        val want = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) want.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = want.filter { !has(it) }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 3)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        // Микрофонът влиза в услугата само при старт — рестарт, ако тя вече върви
        if (code == 3 && has(Manifest.permission.RECORD_AUDIO) && SosService.running) {
            stopService(Intent(this, SosService::class.java))
            root.postDelayed({ startForegroundService(Intent(this, SosService::class.java)); render() }, 600)
        }
        render()
    }

    private var state: TextView? = null
    private var shownN = 0

    private fun showState() {
        val on = SosService.connected
        state?.text = if (on) tr("● На линия — тревогите ще стигат до теб", "● Online — alarms will reach you") else tr("○ Свързва се… провери интернета", "○ Connecting… check your internet")
        state?.setTextColor(if (on) GREEN else 0xFFB26A00.toInt())
    }

    private val watch = object : Runnable {
        override fun run() {
            // първото свързване дава номера, спряна услуга сменя бутоните — тогава екранът се рисува наново
            if (Prefs.n(this@MainActivity) != shownN || SosService.running != (state != null)) render() else showState()
            root.postDelayed(this, 2000)
        }
    }

    override fun onPause() { super.onPause(); root.removeCallbacks(watch) }

    private fun render() {
        root.removeAllViews()
        state = null
        root.addView(TextView(this).apply {
            text = if (Lang.bg) "EN" else "БГ"
            contentDescription = if (Lang.bg) "English" else "Български"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.DKGRAY)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = GradientDrawable().apply { setStroke(dp(1), Color.GRAY); cornerRadius = dp(18).toFloat() }
            setOnClickListener {
                Lang.set(this@MainActivity, if (Lang.bg) "en" else "bg")
                if (SosService.running) startForegroundService(Intent(this@MainActivity, SosService::class.java))
                render()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END })
        val n = Prefs.n(this)
        shownN = n
        text(if (n > 0) tr("SOS · Помощ $n", "SOS · Help $n") else tr("SOS — помощ наоколо", "SOS — help nearby"), 26f, bold = true, color = RED)
        space()
        val loc = has(Manifest.permission.ACCESS_FINE_LOCATION)
        val mic = has(Manifest.permission.RECORD_AUDIO)
        if (SosService.running) {
            text("", 16f, bold = true)
            state = root.getChildAt(root.childCount - 1) as TextView
            showState()
            button(tr("Спри", "Stop")) {
                Prefs.setOn(this, false)
                stopService(Intent(this, SosService::class.java))
                root.postDelayed({ render() }, 300)
            }
        } else {
            button(tr("Включи", "Turn on"), primary = true) {
                if (!loc || !mic) { askMissing() }
                if (!loc) { toast(tr("Първо разреши локация", "Allow location first")); return@button }
                Prefs.setOn(this, true)
                startForegroundService(Intent(this, SosService::class.java))
                root.postDelayed({ render() }, 800)
            }
        }
        space()
        // ---------- разрешения ----------
        val notif = Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS)
        val overlay = Settings.canDrawOverlays(this)
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val battery = pm.isIgnoringBatteryOptimizations(packageName)

        val all = loc && mic && notif && overlay && battery
        text(if (all) tr("✓ Всички разрешения са дадени", "✓ All permissions granted") else tr("Нужни разрешения", "Permissions needed"),
            if (all) 15f else 18f, bold = !all, color = if (all) GREEN else Color.BLACK)
        perm(tr("Локация", "Location"), loc) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
        }
        perm(tr("Микрофон (за гласовото съобщение)", "Microphone (for the voice message)"), mic) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 3)
        }
        perm(tr("Известия", "Notifications"), notif) {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
        perm(tr("Бутон над приложенията", "Button over other apps"), overlay) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        if (!overlay) {
            text(tr("Без това разрешение червеният бутон не се вижда.", "Without this permission the red button is not visible."), 14f, color = RED)
            if (Build.VERSION.SDK_INT >= 35) {
                text(tr("Ако телефонът откаже: натисни бутона отдолу → ⋮ горе вдясно → „Разрешаване на ограничените настройки“. После опитай пак.", "If the phone refuses: press the button below → ⋮ at the top right → “Allow restricted settings”. Then try again."), 14f)
                button(tr("Отвори настройките на SOS", "Open SOS settings"), secondary = true) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            }
        }
        perm(tr("Без спиране от батерията", "Not stopped by battery saver"), battery) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        space()

        text(tr("Как работи", "How it works"), 18f, bold = true)
        text(tr("Докосни червения бутон веднъж → избираш „Нападнаха ме“ или „Замерят коли“. Ако не избереш нищо, SOS тръгва сам след 5 сек.\n\nЗадържане 2 сек → SOS веднага.\n\nSOS стига до хората наоколо (7 км) и записва глас до 20 сек. „Замерят коли“ предупреждава хората до 3 км за мястото, без номера и колата ти.", "Tap the red button once → choose “I was attacked” or “Cars pelted”. If you choose nothing, SOS goes out by itself after 5 sec.\n\nHold 2 sec → SOS at once.\n\nSOS reaches people nearby (7 km) and records up to 20 sec of voice. “Cars pelted” warns people within 3 km about the spot, without your number or car."), 15f)
        space()

        // ---------- настройки на тревогата ----------
        text(tr("При тревога", "During an alarm"), 18f, bold = true)
        check(tr("Давай точна локация", "Share exact location"), Prefs.exact(this),
            tr("Изключено: виждат само района (~300 м). Можеш да я включиш и по време на тревогата.", "Off: others see only the area (~300 m). You can turn it on during the alarm too.")) {
            Prefs.setExact(this, it)
        }
        check(tr("След гласовото съобщение отвори 112", "Open 112 after the voice message"), Prefs.call112(this), null) { Prefs.setCall112(this, it) }
        check(tr("Получавай тревоги от други", "Receive alarms from others"), Prefs.receive(this), null) {
            Prefs.setReceive(this, it)
            if (SosService.running) startForegroundService(Intent(this, SosService::class.java))
        }
        space()

        // ---------- телефон за връзка ----------
        text(tr("Телефон за връзка (по желание)", "Contact phone (optional)"), 18f, bold = true)
        val phone = Prefs.phone(this)
        if (phone != null) text(phone, 16f, bold = true)
        text(tr("Който получи тревогата ти, може да натисне „Обади му се“ и ти виждаш кой е. Номерът се трие с тревогата. Внимавай: ако се криеш, звъненето може да те издаде — изключи звука.", "Anyone who gets your alarm can press “Call them”, and you see who did. The number is deleted with the alarm. Careful: if you are hiding, ringing may give you away — mute the phone."), 13f, color = Color.GRAY)
        button(if (phone == null) tr("Добави телефон", "Add a phone") else tr("Смени телефона", "Change the phone")) { askPhone() }
        if (phone != null) button(tr("Махни телефона", "Remove the phone"), secondary = true) { Prefs.setPhone(this, null); render() }
        space()

        // ---------- моята кола ----------
        text(tr("Моята кола (по желание)", "My car (optional)"), 18f, bold = true)
        val car = Prefs.car(this)
        if (car != null) {
            root.addView(ImageView(this).apply {
                setImageBitmap(carBitmap(car, dp(260)))
                contentDescription = car.label(Lang.bg)
            })
            text(car.label(Lang.bg), 16f, bold = true)
        }
        text(tr("Помага да те познаят отдалеч. Виждат я само тези, до които стига твоята тревога, и се трие с нея. Не се праща номер на кола.", "Helps people spot you. Only those who get your alarm see it, and it is deleted with the alarm. No plate number is sent."), 13f, color = Color.GRAY)
        button(if (car == null) tr("Избери кола", "Choose a car") else tr("Смени колата", "Change the car")) { pickCar() }
        if (car != null) button(tr("Махни колата", "Remove the car"), secondary = true) { Prefs.setCar(this, null); render() }
        space()

        button("📞 112", secondary = true) {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:112")))
        }
        space()
        text(tr("Без регистрация. Не се пазят име или история на движението. Гласът, позицията, колата и телефонът (ако си ги добавил) се трият с тревогата (до 30 мин), местата със замеряне — 2 часа след последното потвърждение. При непосредствена опасност звънни на 112 — приложението не е спешна служба и не гарантира, че някой ще дойде.", "No sign-up. No name or movement history is stored. Voice, position, car and phone number (if you added them) are deleted with the alarm (within 30 min), pelting spots 2 hours after the last confirmation. In immediate danger call 112 — this app is not an emergency service and does not guarantee that anyone will come."), 13f, color = Color.GRAY)
    }

    private fun askPhone() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_PHONE
            hint = "0888 123 456"
            setText(Prefs.phone(this@MainActivity) ?: "")
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Телефон за връзка", "Contact phone"))
            .setView(LinearLayout(this).apply { setPadding(dp(22), dp(8), dp(22), 0); addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)) })
            .setPositiveButton(tr("Запази", "Save")) { _, _ ->
                val p = Prefs.cleanPhone(input.text.toString())
                if (p == null) toast(tr("Това не прилича на телефонен номер", "This does not look like a phone number")) else Prefs.setPhone(this, p)
                render()
            }
            .setNegativeButton(tr("Отказ", "Cancel"), null)
            .show()
    }

    // ---------- избор на кола: марка → модел → година → цвят ----------
    private fun pickCar() {
        val other = tr("Друга марка…", "Another make…")
        choose(tr("Марка", "Make"), CarArt.brands + other) { b ->
            val list = CarArt.brands.getOrNull(b)?.let { CarArt.of(it) } ?: CarArt.others
            val names = list.map { if (b < CarArt.brands.size) it.name else if (Lang.bg) it.body.bg else it.body.en }
            choose(tr("Модел", "Model"), names) { m ->
                val years = (Calendar.getInstance().get(Calendar.YEAR) downTo 1990).toList()
                choose(tr("Година", "Year"), years.map { it.toString() }) { y ->
                    choose(tr("Цвят", "Colour"), CarArt.colors.map { if (Lang.bg) it.bg else it.en }) { c ->
                        Prefs.setCar(this, Car(list[m], years[y], CarArt.colors[c]))
                        render()
                    }
                }
            }
        }
    }

    private fun choose(title: String, items: List<String>, done: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setItems(items.toTypedArray()) { _, i -> done(i) }.show()
    }

    // ---------- малки помощници за UI ----------
    private val RED = 0xFFD32F2F.toInt()
    private val GREEN = 0xFF2E7D32.toInt()
    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun space() = root.addView(View(this), LinearLayout.LayoutParams(1, dp(14)))

    private fun text(s: String, size: Float, bold: Boolean = false, color: Int = Color.BLACK) {
        root.addView(TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(4))
        })
    }

    private fun button(label: String, secondary: Boolean = false, primary: Boolean = false, onClick: (Button) -> Unit) {
        root.addView(Button(this).apply {
            text = label
            if (secondary) alpha = 0.85f
            if (primary) {
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                setPadding(0, dp(16), 0, dp(16))
                background = GradientDrawable().apply { setColor(0xFFE5121F.toInt()); cornerRadius = dp(12).toFloat() }
            }
            setOnClickListener { onClick(this) }
        })
    }

    private fun check(label: String, on: Boolean, hint: String?, onChange: (Boolean) -> Unit) {
        root.addView(CheckBox(this).apply {
            text = label
            textSize = 16f
            isChecked = on
            setOnCheckedChangeListener { _, v -> onChange(v) }
        })
        if (hint != null) root.addView(TextView(this).apply {
            text = hint
            textSize = 13f
            setTextColor(Color.GRAY)
            setPadding(dp(32), 0, 0, dp(6))
        })
    }

    private fun perm(label: String, ok: Boolean, fix: () -> Unit) {
        if (!ok) button(tr("Разреши: $label", "Allow: $label")) { fix() }
    }
}
