package net.brilliantw.launcher

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.system.Os
import android.webkit.WebView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : TauriActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    Os.setenv("BRILLIANT_LAUNCHER_HOME", filesDir.resolve("BrilliantLauncher").absolutePath, false)
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    if (resources.configuration.smallestScreenWidthDp < 600) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    hideSystemBars()
    shortcutOf(intent)?.let { pendingShortcut = it }
    NotifyWorker.schedule(this)
    publishPlayShortcut()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    shortcutOf(intent)?.let { pendingShortcut = it }
  }

  private fun shortcutOf(intent: Intent?): String? {
    val action = intent?.getStringExtra(SHORTCUT) ?: return null
    return if (action != "play" || intent.getStringExtra(TOKEN) == playToken()) action else null
  }

  private fun playToken(): String {
    val prefs = getSharedPreferences("brilliant_shortcuts", MODE_PRIVATE)
    return prefs.getString("play", null) ?: java.util.UUID.randomUUID().toString().also { prefs.edit().putString("play", it).apply() }
  }

  private fun publishPlayShortcut() {
    val open = Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(SHORTCUT, "play").putExtra(TOKEN, playToken())
    val shortcut = ShortcutInfoCompat.Builder(this, "quick_play")
      .setShortLabel(getString(R.string.shortcut_play))
      .setLongLabel(getString(R.string.shortcut_play_long))
      .setIcon(IconCompat.createWithResource(this, R.drawable.shortcut_play))
      .setIntent(open)
      .setRank(0)
      .build()
    runCatching { ShortcutManagerCompat.pushDynamicShortcut(this, shortcut) }
  }

  override fun onWebViewCreate(webView: WebView) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
    }
    webView.settings.setSupportZoom(false)
    webView.settings.builtInZoomControls = false
    webView.settings.displayZoomControls = false
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        webView.evaluateJavascript("window.__brilliantBack?.() === true") { handled ->
          if (handled != "true") moveTaskToBack(true)
        }
      }
    })
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) hideSystemBars()
  }

  private fun hideSystemBars() {
    WindowCompat.getInsetsController(window, window.decorView).apply {
      systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
      hide(WindowInsetsCompat.Type.systemBars())
    }
  }

  companion object {
    const val SHORTCUT = "shortcut"
    const val TOKEN = "shortcut_token"
    @Volatile var pendingShortcut: String? = null
  }
}
