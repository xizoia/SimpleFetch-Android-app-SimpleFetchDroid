package cn.b4qaq.simplefetchdroid.misync

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 小米账号二次验证全屏页：独立 Activity 承载 WebView（避免在 Dialog 独立窗口中
 * WebView 渲染黑屏 / IME 遮挡），与 OronBox 的独立验证页面一致。
 * 验证完成后从 CookieManager 读取 passToken / userId / cUserId 回传给 MiSyncDialog 续登。
 */
class MiTwoFactorActivity : Activity() {

    companion object {
        const val EXTRA_URL = "extra_mi_verify_url"
        const val EXTRA_COOKIE = "extra_mi_verify_cookie"

        fun createIntent(context: Context, url: String): Intent =
            Intent(context, MiTwoFactorActivity::class.java).putExtra(EXTRA_URL, url)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var errorView: TextView? = null
    private var completed = false
    private var verifyUrl = ""

    private val pollCookies = object : Runnable {
        override fun run() {
            if (completed) return
            checkCookies(notifyMissing = false)
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        verifyUrl = intent.getStringExtra(EXTRA_URL) ?: ""
        val dark = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        val bg = if (dark) 0xFF111214.toInt() else 0xFFF7F8FA.toInt()
        val onSurface = if (dark) 0xFFECEEF2.toInt() else 0xFF1F2329.toInt()
        val onVariant = if (dark) 0xFF9AA0A6.toInt() else 0xFF6B7280.toInt()
        val primary = if (dark) 0xFF7AA8FF.toInt() else 0xFF3D7DFE.toInt()
        val divider = if (dark) 0xFF26282D.toInt() else 0xFFE5E7EB.toInt()

        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(bg))
        @Suppress("DEPRECATION")
        window.statusBarColor = bg
        @Suppress("DEPRECATION")
        window.navigationBarColor = bg
        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        } catch (_: Exception) { }

        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            fitsSystemWindows = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        val titleBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(10), px(16), px(10))
        }
        val title = TextView(this).apply {
            text = "小米账号 · 二次验证"
            textSize = 17f
            setTextColor(onSurface)
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        val spacer = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        val backBtn = TextView(this).apply {
            text = "返回登录"
            textSize = 15f
            setTextColor(primary)
            setPadding(px(8), px(6), px(4), px(6))
            setOnClickListener { finish() }
        }
        titleBar.addView(title)
        titleBar.addView(spacer)
        titleBar.addView(backBtn)
        root.addView(titleBar)

        val hint = TextView(this).apply {
            text = "请完成验证（短信 / 扫码等），完成后点击下方「我已完成验证」自动继续登录。"
            textSize = 12f
            setTextColor(onVariant)
            setPadding(px(16), 0, px(16), px(10))
        }
        root.addView(hint)

        val err = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#E5484D"))
            visibility = View.GONE
            setPadding(px(16), 0, px(16), px(6))
        }
        errorView = err
        root.addView(err)

        val wv = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                loadWithOverviewMode = true
                useWideViewPort = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                cacheMode = WebSettings.LOAD_DEFAULT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                }
                userAgentString = MiAccountSync.DEFAULT_UA
            }
            setWebViewClient(object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = false

                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = false

                override fun onPageFinished(view: WebView, url: String) {
                    if (!completed) checkCookies(notifyMissing = false)
                }

                override fun onReceivedError(
                    view: WebView, request: WebResourceRequest?, error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) {
                        err.visibility = View.VISIBLE
                        err.text = "验证页加载失败：${error?.description ?: "网络错误"}，可尝试返回登录重试"
                    }
                }
            })
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                setAcceptThirdPartyCookies(wv, true)
            }
        }
        webView = wv
        root.addView(
            wv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            ).apply { topMargin = px(4) },
        )

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(px(16), px(8), px(16), px(8))
        }
        val doneBtn = TextView(this).apply {
            text = "我已完成验证"
            textSize = 15f
            setTextColor(primary)
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            setPadding(px(12), px(8), px(4), px(8))
            setOnClickListener {
                if (!checkCookies(notifyMissing = true)) {
                    Toast.makeText(this@MiTwoFactorActivity, "尚未检测到验证成功，请完成验证后再试", Toast.LENGTH_SHORT).show()
                }
            }
        }
        bottomBar.addView(doneBtn)
        root.addView(bottomBar)

        setContentView(root)

        // 状态栏图标外观：DecorView attach 后才能拿到 insetsController（onCreate 早期为 null 会 NPE）
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (Build.VERSION.SDK_INT >= 30) {
                    val c = window.insetsController ?: return
                    try {
                        val statusFlag = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        val navFlag = android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                        c.setSystemBarsAppearance(if (dark) 0 else statusFlag, statusFlag)
                        c.setSystemBarsAppearance(if (dark) 0 else navFlag, navFlag)
                    } catch (_: Exception) { }
                }
            }

            override fun onViewDetachedFromWindow(v: View) { }
        })

        if (verifyUrl.isEmpty()) {
            err.visibility = View.VISIBLE
            err.text = "缺少验证地址，请返回登录重试"
        } else {
            wv.loadUrl(verifyUrl)
            handler.postDelayed(pollCookies, 1000L)
        }
    }

    /** 读取验证页 cookie；检测到 passToken 即自动完成并返回。 */
    private fun checkCookies(notifyMissing: Boolean): Boolean {
        if (completed) return true
        val cookies = LinkedHashMap<String, String>()
        try {
            val cm = CookieManager.getInstance()
            val urls = buildList {
                add("https://account.xiaomi.com")
                add("https://mi.com")
                if (verifyUrl.isNotEmpty()) add(verifyUrl)
            }
            for (u in urls) {
                val raw = cm.getCookie(u) ?: ""
                for (part in raw.split(";")) {
                    val i = part.indexOf('=')
                    if (i <= 0) continue
                    val k = part.substring(0, i).trim()
                    val v = part.substring(i + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) cookies[k] = v
                }
                if (!cookies.containsKey("passToken") && !notifyMissing) continue
            }
        } catch (_: Exception) {
            return false
        }
        val passToken = cookies["passToken"] ?: ""
        if (passToken.isEmpty()) return false
        completed = true
        handler.removeCallbacks(pollCookies)
        val header = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val data = Intent().putExtra(EXTRA_COOKIE, header)
        setResult(RESULT_OK, data)
        finish()
        return true
    }

    override fun onBackPressed() {
        finish()
    }

    override fun onDestroy() {
        completed = true
        handler.removeCallbacksAndMessages(null)
        try { webView?.destroy() } catch (_: Exception) { }
        webView = null
        super.onDestroy()
    }
}
