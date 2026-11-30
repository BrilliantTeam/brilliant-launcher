package net.brilliantw.launcher

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

class NotifyWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
  private val root = File(context.filesDir, "BrilliantLauncher")
  private val stateFile = File(root, "notify-state.json")

  override fun doWork(): Result {
    val config = runCatching { JSONObject(File(root, "config.json").readText()) }.getOrNull() ?: return Result.success()
    if (!config.optBoolean("notifications", true) || !NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) return Result.success()
    val text = Texts.of(config.optString("language", "zh-TW"))
    val state = runCatching { JSONObject(stateFile.readText()) }.getOrDefault(JSONObject())
    runCatching { announcements(state, text) }
    runCatching { reports(config, state, text) }
    runCatching { stateFile.writeText(state.toString()) }
    return Result.success()
  }

  private fun announcements(state: JSONObject, text: Texts) {
    val messages = BOARDS.flatMap { board ->
      val page = JSONObject(get("$SITE/api/announcements/plain?ch=$board"))
      page.optJSONArray("messages").objects()
    }.sortedByDescending { it.optString("time").toLongOrNull() ?: 0 }
    val newest = messages.firstOrNull()?.optString("time")?.toLongOrNull() ?: return
    val seen = state.optLong("announcement", 0)
    if (seen > 0) {
      messages.filter { (it.optString("time").toLongOrNull() ?: 0) > seen }.take(3).reversed().forEach { message ->
        val lines = linesOf(message)
        val title = lines.firstOrNull() ?: text.imageOnly
        show(message.optString("id").hashCode(), text.news, title, lines.drop(1).joinToString("\n").ifBlank { title }, "news")
      }
    }
    if (newest > seen) state.put("announcement", newest)
  }

  private fun reports(config: JSONObject, state: JSONObject, text: Texts) {
    val mine = config.optJSONArray("myReports").objects().filter { it.optString("id").isNotEmpty() && it.optString("token").isNotEmpty() }
    if (mine.isEmpty()) return
    val items = JSONArray(mine.map { JSONObject().put("id", it.optString("id")).put("token", it.optString("token")) })
    val reports = JSONObject(post("$SITE/api/launcher/reports/status", JSONObject().put("items", items).toString())).optJSONArray("reports").objects()
    val alerted = state.optJSONObject("reports") ?: JSONObject().also { state.put("reports", it) }
    for (report in reports) {
      val id = report.optString("id")
      val replies = report.optJSONArray("messages").objects().filter { it.optString("kind") == "admin" }
      val known = if (alerted.has(id)) alerted.optInt(id) else mine.firstOrNull { it.optString("id") == id }?.optInt("alerted", 0) ?: 0
      if (replies.size > known) {
        val reply = replies.last().optString("text").trim()
        show(id.hashCode(), text.reports, text.replied, reply.ifEmpty { text.replied }, "reports", report.optString("cause"))
      }
      alerted.put(id, replies.size)
    }
  }

  private fun show(id: Int, channelName: String, title: String, body: String, shortcut: String, summary: String = "") {
    val context = applicationContext
    val manager = context.getSystemService(NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      manager.createNotificationChannel(NotificationChannel(shortcut, channelName, NotificationManager.IMPORTANCE_DEFAULT))
    }
    val open = Intent(context, MainActivity::class.java).putExtra(MainActivity.SHORTCUT, shortcut).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    val notification = NotificationCompat.Builder(context, shortcut)
      .setSmallIcon(R.drawable.notif_icon)
      .setContentTitle(title.take(80))
      .setContentText(body.lineSequence().firstOrNull { it.isNotBlank() } ?: body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(body.take(2000)).also { if (summary.isNotBlank()) it.setSummaryText(summary.take(60)) })
      .setSubText(channelName)
      .setContentIntent(PendingIntent.getActivity(context, shortcut.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
      .setAutoCancel(true)
      .build()
    runCatching { manager.notify(id, notification) }
  }

  private fun request(url: String, body: String?): String {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
      connection.connectTimeout = 15000
      connection.readTimeout = 15000
      val version = runCatching { applicationContext.packageManager.getPackageInfo(applicationContext.packageName, 0).versionName }.getOrNull() ?: ""
      connection.setRequestProperty("User-Agent", "BrilliantLauncher/$version (android)")
      if (body != null) {
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write(body.toByteArray()) }
      }
      if (connection.responseCode !in 200..299) error("HTTP ${connection.responseCode}")
      return connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
      connection.disconnect()
    }
  }

  private fun get(url: String) = request(url, null)
  private fun post(url: String, body: String) = request(url, body)

  private class Texts(val news: String, val reports: String, val replied: String, val imageOnly: String) {
    companion object {
      fun of(language: String) = when (language) {
        "zh-CN" -> Texts("辉煌公告", "回报回复", "辉煌管理员回复了你的回报", "（附图公告）")
        "en" -> Texts("Brilliant announcements", "Report replies", "A Brilliant admin replied to your report", "(Image announcement)")
        else -> Texts("輝煌公告", "回報回覆", "輝煌管理員回覆了你的回報", "（附圖公告）")
      }
    }
  }

  companion object {
    private const val SITE = "https://www.brilliantw.net"
    private val BOARDS = listOf("general", "event", "update")

    fun schedule(context: Context) {
      val request = PeriodicWorkRequestBuilder<NotifyWorker>(15, TimeUnit.MINUTES)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .build()
      WorkManager.getInstance(context).enqueueUniquePeriodicWork("brilliant-notify", ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun linesOf(message: JSONObject): List<String> = message.optJSONArray("lines").objects()
      .filter { it.optString("k") != "gap" }
      .map { line -> line.optString("k") to line.optJSONArray("r").objects().filter { !it.has("e") && !(it.has("c") && it.optString("t").startsWith("@")) }.joinToString("") { it.optString("t") }.replace(Regex("\\s+"), " ").trim() }
      .filter { it.second.isNotEmpty() }
      .dropWhile { it.first == "small" }
      .map { it.second }

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
  }
}
