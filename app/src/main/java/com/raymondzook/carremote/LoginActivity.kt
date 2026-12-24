package com.raymondzook.carremote

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Ford sign-in in a WebView loading Ford's own login page.
 * Credentials are entered only on Ford's page, never into our UI.
 * The fordapp://userauthorized redirect code is intercepted.
 */
class LoginActivity : Activity() {
    private var codeVerifier: String = ""
    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        codeVerifier = FordApi.newCodeVerifier()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0C0A08.toInt())
        }
        val header = TextView(this).apply {
            text = "Sign in on Ford's page below. Tip: use a secondary Ford account invited as an additional driver — see the main screen for why."
            setTextColor(0xFFECEFF1.toInt())
            textSize = 15f
            setPadding(40, 32, 40, 24)
        }
        val progress = ProgressBar(this).apply { isIndeterminate = true }
        val web = WebView(this)
        web.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (url.startsWith("fordapp://")) {
                    val code = FordApi.parseRedirectCode(url)
                    if (code != null && !handled) {
                        handled = true
                        finishLogin(code)
                    } else if (!handled) {
                        handled = true
                        fail("Ford sign-in was cancelled or returned no code.")
                    }
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView, url: String) {
                progress.visibility = android.view.View.GONE
            }
        }
        root.addView(header)
        root.addView(progress)
        root.addView(web)
        setContentView(root)
        web.loadUrl(FordApi.authorizeUrl(codeVerifier))
    }

    private fun finishLogin(code: String) {
        Toast.makeText(this, "Signing in…", Toast.LENGTH_SHORT).show()
        Executors.newSingleThreadExecutor().execute {
            try {
                FordApi.completeLogin(this, code, codeVerifier)
                val vehicles = try { FordApi.fetchGarage(this) } catch (e: Exception) { emptyList() }
                Shortcuts.publish(this)
                for (v in vehicles) {
                    try { FordApi.fetchState(this, v) } catch (e: Exception) { }
                }
                Surfaces.refresh(this, publishWear = true)
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (vehicles.isEmpty()) "Signed in. Tap Refresh garage."
                        else "Signed in — ${vehicles.size} vehicle(s) found.",
                        Toast.LENGTH_LONG
                    ).show()
                    setResult(RESULT_OK)
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread { fail(e.message ?: "Sign-in failed.") }
            }
        }
    }

    private fun fail(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        setResult(RESULT_CANCELED)
        finish()
    }
}
