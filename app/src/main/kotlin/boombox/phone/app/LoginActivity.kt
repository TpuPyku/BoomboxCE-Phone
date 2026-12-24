// LoginActivity.kt - the Google login as Metrolist does it: Google's own page in a WebView; once it lands on
// music.youtube.com, that site's cookies (SAPISID among them) are the login. No password passes through this app.
// An account of the phone (EXTRA_ACCOUNT, picked in Android's own list): Android is asked for a login page of that
// account (it asks the user itself); refused - the usual page with the address already typed.
package boombox.phone.app

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

class LoginActivity : Activity() {
    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)   // (a clean login: not someone's half-left session)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) = check(url)
            override fun onPageFinished(view: WebView, url: String) = check(url)
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) failed(request.url.host.orEmpty(), error.description)
            }
        }
        setContentView(web)
        val name = intent.getStringExtra(EXTRA_ACCOUNT)
        if (name == null) web.loadUrl(START) else ofPhone(name)
    }

    private fun ofPhone(name: String) {
        val typed = START + "&Email=" + Uri.encode(name)
        AccountManager.get(this).getAuthToken(Account(name, GOOGLE), "weblogin:service=youtube&continue=$NEXT", null, this, { f ->
            val url = runCatching { f.result.getString(AccountManager.KEY_AUTHTOKEN) }.getOrNull()   // (a secret: not logged)
            if (!isDestroyed) web.loadUrl(if (url != null && url.startsWith("https://accounts.google.com/")) url else typed)
        }, null)
    }

    // Google ends the login on accounts.youtube.com and www.youtube.com (their cookies are set there): a network that
    // does not let the phone to YouTube breaks it right after the second factor
    private fun failed(host: String, why: CharSequence) {
        if (isFinishing || isDestroyed) return
        val yt = host == "youtube.com" || host.endsWith(".youtube.com")
        AlertDialog.Builder(this).setTitle(if (yt) "YouTube не открывается" else "Страница не открылась")
            .setMessage((if (yt) "Google подтвердил вход и отправил дальше на YouTube, но эта сеть телефон туда не пускает. " +
                "Музыка и видео через неё тоже не пойдут. Подключите телефон к другой сети и нажмите «Повторить»."
                else "Проверьте интернет на телефоне и нажмите «Повторить».") + "\n\n$host: $why")
            .setPositiveButton("Повторить") { _, _ -> web.reload() }
            .setNegativeButton("Закрыть") { _, _ -> finish() }.show()
    }

    private fun check(url: String) {
        if (!url.startsWith("https://music.youtube.com")) return
        val cookie = CookieManager.getInstance().getCookie("https://music.youtube.com") ?: return
        if (!cookie.contains("SAPISID=")) return
        CookieManager.getInstance().flush()
        CookieStore.save(this, cookie)
        setResult(RESULT_OK)
        finish()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ACCOUNT = "account"
        const val GOOGLE = "com.google"
        private const val NEXT =
            "https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F"
        private const val START = "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true&continue=$NEXT"
    }
}
