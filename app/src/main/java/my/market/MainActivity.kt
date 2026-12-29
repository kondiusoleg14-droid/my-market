package my.market

import android.app.*
import android.content.*
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Bundle
import android.widget.*
import org.json.JSONObject
import java.net.URL
import kotlin.concurrent.thread

data class Item(val name: String, val pkg: String, val code: Long, val version: String,
                val about: String, val news: String, val url: String)

class MainActivity : Activity() {
  private lateinit var list: LinearLayout
  private var items = listOf<Item>()
  private val queue = ArrayDeque<Item>()
  private var busy = false

  private val receiver = object : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
      val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
      if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
        @Suppress("DEPRECATION")
        i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { startActivity(it) }
        return
      }
      if (status != PackageInstaller.STATUS_SUCCESS)
        toast("Не установилось: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
      busy = false; render(); next()
    }
  }

  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 48) }
    setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(list) })
    val filter = IntentFilter("my.market.RESULT")
    if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
    else registerReceiver(receiver, filter)
    load()
  }
  override fun onResume() { super.onResume(); render() }
  override fun onDestroy() { unregisterReceiver(receiver); super.onDestroy() }

  private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

  private fun load() = thread {
    try {
      val a = JSONObject(URL(BuildConfig.CATALOG + "?t=" + System.currentTimeMillis()).readText()).getJSONArray("apps")
      val result = (0 until a.length()).map { n -> a.getJSONObject(n).run {
        Item(getString("name"), getString("package"), getLong("versionCode"), optString("version"),
             optString("about"), optString("news"), getString("apk")) } }
      runOnUiThread { items = result; render() }
    } catch (e: Exception) { runOnUiThread { toast("Каталог не загрузился: ${e.message}") } }
  }

  @Suppress("DEPRECATION")
  private fun installed(pkg: String): Long? = try {
    val p = packageManager.getPackageInfo(pkg, 0)
    if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
  } catch (e: Exception) { null }

  private fun outdated(i: Item) = installed(i.pkg)?.let { it < i.code } == true

  private fun button(label: String, action: () -> Unit) =
    list.addView(Button(this).apply { text = label; setOnClickListener { action() } })

  private fun text(s: String, size: Float) =
    list.addView(TextView(this).apply { text = s; textSize = size; setPadding(0, 8, 0, 8) })

  private fun render() {
    list.removeAllViews()
    text("Мой Маркет", 28f)
    button("Проверить обновления") { load() }
    val old = items.filter { outdated(it) }
    if (old.size > 1) button("Обновить всё (${old.size})") { queue.addAll(old); next() }
    for (i in items) {
      text("\n${i.name}  ${i.version}", 20f)
      text(i.about, 14f)
      if (i.news.isNotEmpty()) text("Что нового: ${i.news}", 13f)
      val have = installed(i.pkg)
      if (have == null) button("Установить") { queue.add(i); next() }
      else {
        if (have < i.code) button("Обновить") { queue.add(i); next() }
        val open = packageManager.getLaunchIntentForPackage(i.pkg)
          ?: packageManager.getLeanbackLaunchIntentForPackage(i.pkg)
        if (open != null) button("Открыть") { startActivity(open) }
      }
    }
  }

  private fun next() {
    if (busy) return
    if (queue.isEmpty()) return
    if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
      queue.clear()
      toast("Разреши установку из этого приложения и нажми кнопку ещё раз")
      startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        android.net.Uri.parse("package:$packageName")))
      return
    }
    val item = queue.removeFirst()
    busy = true
    toast("Скачиваю ${item.name}…")
    thread {
      val installer = packageManager.packageInstaller
      var id = -1
      try {
        id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        installer.openSession(id).use { s ->
          s.openWrite("app.apk", 0, -1).use { out ->
            URL(item.url).openStream().use { it.copyTo(out) }
            s.fsync(out)
          }
          val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
          val done = PendingIntent.getBroadcast(this, id, Intent("my.market.RESULT").setPackage(packageName), flags)
          s.commit(done.intentSender)
        }
      } catch (e: Exception) {
        if (id >= 0) try { installer.abandonSession(id) } catch (_: Exception) {}
        runOnUiThread { busy = false; toast("Ошибка: ${e.message}"); next() }
      }
    }
  }
}
