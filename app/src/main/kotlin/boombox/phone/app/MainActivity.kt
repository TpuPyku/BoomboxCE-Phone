// MainActivity.kt - the app's one screen: the server on / off and the one address for the head unit (the hotspot's,
// big), the Google login, the hint for the head unit (its Wi-Fi to this phone's hotspot; BoomboxCE finds the phone as
// its gateway, or takes the address), the app's version and update (Updater.kt). Below the system bars (edge-to-edge).
package boombox.phone.app

import android.Manifest
import android.accounts.AccountManager
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import boombox.phone.VER

class MainActivity : Activity(), Updater.Screen {
    private lateinit var status: TextView
    private lateinit var address: TextView
    private lateinit var asked: TextView
    private lateinit var account: TextView
    private lateinit var serverBtn: Button
    private lateinit var loginBtn: Button
    private lateinit var batteryBtn: Button
    private lateinit var updateBtn: Button
    private lateinit var updateText: TextView
    private var permitAsked = false   // (Android's settings opened for the update: goes on when back)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()   // (the title is the screen's own first line)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun text(size: Float) = TextView(this).apply { textSize = size; setPadding(0, pad / 2, 0, pad / 2) }
        fun button(label: String, tap: () -> Unit) = Button(this).apply { text = label; setOnClickListener { tap() } }
        col.addView(text(22f).apply { text = "BoomboxCE Phone"; gravity = Gravity.START })
        status = text(16f).also(col::addView)
        address = text(28f).apply { setTypeface(typeface, Typeface.BOLD); setTextIsSelectable(true) }.also(col::addView)
        asked = text(13f).also(col::addView)
        serverBtn = button("") { toggleServer() }.also(col::addView)
        account = text(16f).also(col::addView)
        loginBtn = button("") { toggleLogin() }.also(col::addView)
        batteryBtn = button("Не экономить батарею на сервере") { askBattery() }.also(col::addView)
        updateBtn = button("") { update() }.also(col::addView)
        updateText = text(13f).also(col::addView)
        col.addView(text(14f).apply {
            text = "Как слушать на ГУ:\n" +
                "1. Включите точку доступа на телефоне, подключите ГУ к ней по Wi-Fi.\n" +
                "2. Запустите здесь сервер.\n" +
                "3. BoomboxCE на ГУ сам найдёт телефон (раздел «YouTube Music» на Главной). Если нет — " +
                "на ГУ «BoomboxCE → Настройки → YouTube Music: сервер или телефон», и введите крупный адрес " +
                "выше (порт :8765 можно не набирать).\n" +
                "4. Если ГУ теряет телефон при погашенном экране, нажмите «Не экономить батарею» и в настройках " +
                "телефона разрешите приложению работу в фоне без ограничений (Xiaomi: «Контроль активности» → «Нет " +
                "ограничений» и «Автозапуск»; Samsung: «Батарея» → «Не ограничено»).\n\n" +
                "Вход в Google нужен для «Мне нравится», плейлистов и лайков; поиск, радио и видео — и без него. " +
                "Вход хранится только на этом телефоне (зашифрован ключом телефона)."
        })
        val root = ScrollView(this).apply { addView(col) }
        root.setOnApplyWindowInsetsListener { v, insets ->   // (Android 15+ draws under the bars: the text below them)
            padBars(v, insets)
            insets
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    private fun padBars(v: View, insets: WindowInsets) {
        if (Build.VERSION.SDK_INT >= 30) {
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
        } else {
            @Suppress("DEPRECATION")
            v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight,
                insets.systemWindowInsetBottom)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        Updater.opened(this, this)
        if (permitAsked && packageManager.canRequestPackageInstalls()) Updater.install(this)
        permitAsked = false
    }

    override fun onPause() {
        Updater.screen = null
        super.onPause()
    }

    override fun updateChanged() {
        val v = Updater.version
        updateBtn.text = if (v.isEmpty()) "Проверить обновление" else "Обновить до $v"
        updateText.text = Updater.text.ifEmpty { "Версия $VER" }
    }

    override fun offerUpdate(version: String) {
        AlertDialog.Builder(this).setTitle("Есть новая версия $version")
            .setMessage("У вас $VER. Скачать и установить обновление? Если сервер работает, после установки он запустится " +
                "сам.\n\nПриложение не из Google Play, поэтому Play Защита может показать предупреждение. Тогда нажмите " +
                "«Подробнее» → «Всё равно установить».")
            .setPositiveButton("Скачать") { _, _ -> update() }
            .setNegativeButton("Позже", null).show()
    }

    private fun update() {
        if (Updater.version.isEmpty()) return Updater.check(this, true)
        if (packageManager.canRequestPackageInstalls()) return Updater.install(this)
        AlertDialog.Builder(this).setTitle("Разрешите установку")
            .setMessage("Android ставит обновление, только если приложению это разрешено. Сейчас откроются настройки: " +
                "включите «Разрешить установку из этого источника» и вернитесь назад. Это нужно один раз.")
            .setPositiveButton("Открыть настройки") { _, _ ->
                permitAsked = true
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            }.setNegativeButton("Отмена", null).show()
    }

    private fun refresh() {
        val on = ServerService.running
        val where = ServerService.addresses()
        status.text = when {
            !on -> "Сервер остановлен: ГУ не подключится, пока он не запущен"
            where.isEmpty() -> "Сервер работает, но сети нет: включите точку доступа"
            else -> "Сервер работает. Адрес для ГУ:"
        }
        address.text = if (on && where.isNotEmpty()) "${where[0]}:$PORT" else ""
        address.visibility = if (address.text.isEmpty()) View.GONE else View.VISIBLE
        asked.text = when {
            !on -> ""
            ServerService.lastAsk == 0L || ServerService.requests == 0 -> "ГУ ещё не обращалось"
            else -> "ГУ обращалось в " + android.text.format.DateFormat.format("HH:mm:ss", ServerService.lastAsk) +
                " (запросов: ${ServerService.requests})"
        }
        serverBtn.text = if (on) "Остановить сервер" else "Запустить сервер"
        val logged = CookieStore.load(this) != null
        account.text = if (logged) "Вход в Google выполнен" else "Без входа в Google"
        loginBtn.text = if (logged) "Выйти из Google" else "Войти в Google (YouTube Music)"
        val pm = getSystemService(PowerManager::class.java)
        batteryBtn.isEnabled = !pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun toggleServer() {
        val i = Intent(this, ServerService::class.java)
        if (ServerService.running) startService(i.setAction(ServerService.ACTION_STOP)) else startForegroundService(i)
        status.postDelayed(::refresh, 500)
    }

    private fun restartServer() {   // (the login changed: the server takes the new cookies)
        if (!ServerService.running) return
        stopService(Intent(this, ServerService::class.java))
        startForegroundService(Intent(this, ServerService::class.java))
    }

    private fun toggleLogin() {
        if (CookieStore.load(this) != null) {
            CookieStore.clear(this)
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            restartServer()
            refresh()
        } else AlertDialog.Builder(this).setTitle("Войти в Google")
            .setItems(arrayOf("Аккаунт с этого телефона", "Другой аккаунт (ввести вручную)")) { _, i ->
                if (i == 0) pickAccount() else login(null)
            }.show()
    }

    private fun pickAccount() {   // (Android's own list: the app sees only the one picked, no permission needed)
        try {
            startActivityForResult(AccountManager.newChooseAccountIntent(null, null, arrayOf(LoginActivity.GOOGLE), null, null,
                null, null), 3)
        } catch (e: ActivityNotFoundException) {
            login(null)
        }
    }

    private fun login(account: String?) =
        startActivityForResult(Intent(this, LoginActivity::class.java).putExtra(LoginActivity.EXTRA_ACCOUNT, account), 2)

    @Deprecated("the platform's own, without AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 2 && resultCode == RESULT_OK) restartServer()
        if (requestCode == 3 && resultCode == RESULT_OK) data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.let(::login)
        refresh()
    }

    private fun askBattery() {
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }
}
