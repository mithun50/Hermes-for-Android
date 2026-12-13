package io.github.mithun50.hermes.phone

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.os.StatFs
import android.os.VibrationEffect
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.mithun50.hermes.ffi.PhoneToolHandler
import io.github.mithun50.hermes.ffi.PhoneToolResult
import io.github.mithun50.hermes.ffi.PhoneToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** One phone ability exposed to Hermes as an MCP tool. */
data class PhoneTool(
    val name: String,
    val title: String,
    val description: String,
    val schema: String,
    /** Runtime permissions it needs; missing ones are reported back to the agent. */
    val permissions: List<String> = emptyList(),
)

private fun obj(vararg props: Pair<String, String>, required: List<String> = emptyList()): String {
    val p = props.joinToString(",") { (k, v) -> "\"$k\":$v" }
    val r = required.joinToString(",") { "\"$it\"" }
    return """{"type":"object","properties":{$p},"required":[$r],"additionalProperties":false}"""
}

private const val STR = """{"type":"string"}"""

/**
 * Implementations of the phone tools. Everything runs on MCP worker threads; calls that must
 * touch the main looper (TTS init) hop there and wait. Anything that would start an activity
 * from the background becomes a tap-to-open notification instead (Android blocks the former).
 */
class PhoneTools(private val context: Context, private val isEnabled: (String) -> Boolean) : PhoneToolHandler {

    val all: List<PhoneTool> = listOf(
        PhoneTool("phone_status", "Phone status", "Battery level and charging, network type, free storage, local time and timezone, device model and Android version.", obj()),
        PhoneTool(
            "notify", "Send a notification", "Show a notification on the user's phone. Use for reminders, results of long tasks, or anything the user should see later.",
            obj("title" to STR, "text" to STR, required = listOf("title", "text")), listOf(Manifest.permission.POST_NOTIFICATIONS),
        ),
        PhoneTool("speak", "Speak aloud", "Say text out loud with the phone's text-to-speech voice.", obj("text" to STR, "language" to """{"type":"string","description":"BCP-47 tag, e.g. en-US"}""", required = listOf("text"))),
        PhoneTool("vibrate", "Vibrate", "Vibrate the phone briefly to get the user's attention.", obj("ms" to """{"type":"integer","minimum":50,"maximum":3000}""")),
        PhoneTool("flashlight", "Flashlight", "Turn the camera flashlight on or off.", obj("on" to """{"type":"boolean"}""", required = listOf("on"))),
        PhoneTool(
            "set_volume", "Set volume", "Set a volume stream as a percentage.",
            obj("stream" to """{"type":"string","enum":["media","ring","alarm","notification"]}""", "percent" to """{"type":"integer","minimum":0,"maximum":100}""", required = listOf("stream", "percent")),
        ),
        PhoneTool("clipboard_set", "Copy to clipboard", "Put text on the phone's clipboard.", obj("text" to STR, required = listOf("text"))),
        PhoneTool("clipboard_get", "Read clipboard", "Read the phone's clipboard. Android only allows this while the Hermes app is open on screen.", obj()),
        PhoneTool(
            "location", "Current location", "Get the phone's current location (latitude, longitude, accuracy).",
            obj(), listOf(Manifest.permission.ACCESS_FINE_LOCATION),
        ),
        PhoneTool("open_url", "Open a link", "Open a URL on the phone. If the app isn't on screen, the user gets a notification to tap.", obj("url" to STR, required = listOf("url"))),
        PhoneTool("share_text", "Share text", "Open the Android share sheet with some text so the user can send it to any app.", obj("text" to STR, required = listOf("text"))),
        PhoneTool("list_apps", "List apps", "List the apps installed on the phone that have a launcher icon (name and package).", obj("query" to """{"type":"string","description":"optional filter"}""")),
        PhoneTool("open_app", "Open an app", "Open an installed app by package name or by its visible name.", obj("app" to STR, required = listOf("app"))),
    )

    val specs: List<PhoneToolSpec> get() = all.filter { isEnabled(it.name) }.map { PhoneToolSpec(it.name, it.description, it.schema) }

    private val notifyIds = AtomicInteger(100)

    override fun call(name: String, argumentsJson: String): PhoneToolResult {
        val tool = all.firstOrNull { it.name == name } ?: return err("Unknown tool $name")
        if (!isEnabled(name)) return err("The user has turned off the \"${tool.title}\" tool in the Hermes app.")
        val missing = tool.permissions.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            return err("Permission not granted: ${missing.joinToString { it.substringAfterLast('.') }}. Ask the user to allow it in the Hermes app → Phone tools.")
        }
        val a = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrDefault(JsonObject(emptyMap()))
        return try {
            when (name) {
                "phone_status" -> ok(status())
                "notify" -> notify(a.s("title") ?: "Hermes", a.s("text").orEmpty())
                "speak" -> speak(a.s("text").orEmpty(), a.s("language"))
                "vibrate" -> vibrate((a.i("ms") ?: 300).coerceIn(50, 3000))
                "flashlight" -> torch(a.b("on") ?: true)
                "set_volume" -> volume(a.s("stream") ?: "media", (a.i("percent") ?: 50).coerceIn(0, 100))
                "clipboard_set" -> clipSet(a.s("text").orEmpty())
                "clipboard_get" -> clipGet()
                "location" -> location()
                "open_url" -> openUrl(a.s("url").orEmpty())
                "share_text" -> share(a.s("text").orEmpty())
                "list_apps" -> listApps(a.s("query"))
                "open_app" -> openApp(a.s("app").orEmpty())
                else -> err("Unknown tool $name")
            }
        } catch (e: SecurityException) {
            err("Android refused: ${e.message}")
        } catch (e: Exception) {
            err("${e.javaClass.simpleName}: ${e.message}")
        }
    }

    // ------------------------------------------------------------------ tools

    private fun status(): String {
        val bm = context.getSystemService(BatteryManager::class.java)
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val net = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
        val fs = StatFs(Environment.getDataDirectory().path)
        return buildJsonObject {
            put("battery_percent", level)
            put("charging", charging)
            put("network", net)
            put("metered", caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false)
            put("storage_free_gb", "%.1f".format(fs.availableBytes / 1e9).toDouble())
            put("local_time", ZonedDateTime.now().toString())
            put("timezone", java.util.TimeZone.getDefault().id)
            put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("android", Build.VERSION.RELEASE)
            put("locale", Locale.getDefault().toLanguageTag())
        }.toString()
    }

    private fun channel(id: String, name: String, importance: Int) {
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(id, name, importance))
    }

    private fun postNotification(title: String, text: String, tap: Intent?): Int {
        channel(CHANNEL_AGENT, "Messages from Hermes", NotificationManager.IMPORTANCE_DEFAULT)
        val id = notifyIds.incrementAndGet()
        val b = NotificationCompat.Builder(context, CHANNEL_AGENT)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
        val intent = tap ?: context.packageManager.getLaunchIntentForPackage(context.packageName)
        intent?.let {
            b.setContentIntent(PendingIntent.getActivity(context, id, it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
        }
        context.getSystemService(NotificationManager::class.java).notify(id, b.build())
        return id
    }

    private fun notify(title: String, text: String): PhoneToolResult {
        postNotification(title, text, null)
        return ok("Notification shown.")
    }

    private fun speak(text: String, language: String?): PhoneToolResult {
        if (text.isBlank()) return err("Nothing to say.")
        val done = CountDownLatch(1)
        val status = AtomicReference<String>("timeout")
        val ttsRef = AtomicReference<TextToSpeech?>()
        val tts = TextToSpeech(context) { initStatus ->
            if (initStatus != TextToSpeech.SUCCESS) {
                status.set("no text-to-speech engine available")
                done.countDown()
                return@TextToSpeech
            }
            val t = ttsRef.get() ?: return@TextToSpeech
            language?.let { t.language = Locale.forLanguageTag(it) }
            t.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) { status.set("ok"); done.countDown() }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) { status.set("speech failed"); done.countDown() }
            })
            t.speak(text, TextToSpeech.QUEUE_ADD, null, "hermes")
        }
        ttsRef.set(tts)
        done.await(2, TimeUnit.MINUTES)
        tts.shutdown()
        return if (status.get() == "ok") ok("Spoken.") else err(status.get())
    }

    private fun vibrate(ms: Int): PhoneToolResult {
        val v = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(android.os.Vibrator::class.java)
        }
        v.vibrate(VibrationEffect.createOneShot(ms.toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
        return ok("Vibrated ${ms}ms.")
    }

    private fun torch(on: Boolean): PhoneToolResult {
        val cm = context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return err("This phone has no flashlight.")
        cm.setTorchMode(id, on)
        return ok("Flashlight ${if (on) "on" else "off"}.")
    }

    private fun volume(stream: String, percent: Int): PhoneToolResult {
        val am = context.getSystemService(AudioManager::class.java)
        val s = when (stream) {
            "ring" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification" -> AudioManager.STREAM_NOTIFICATION
            else -> AudioManager.STREAM_MUSIC
        }
        val max = am.getStreamMaxVolume(s)
        am.setStreamVolume(s, (max * percent / 100.0).toInt(), 0)
        return ok("$stream volume set to $percent%.")
    }

    private fun clipSet(text: String): PhoneToolResult {
        val cb = context.getSystemService(ClipboardManager::class.java)
        onMain { cb.setPrimaryClip(ClipData.newPlainText("Hermes", text)) }
        return ok("Copied ${text.length} characters.")
    }

    private fun clipGet(): PhoneToolResult {
        if (!appInForeground()) return err("Android only lets apps read the clipboard while they are on screen. Ask the user to open the Hermes app and try again.")
        val cb = context.getSystemService(ClipboardManager::class.java)
        val text = onMain { cb.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() }
        return if (text.isNullOrEmpty()) ok("(clipboard is empty)") else ok(text)
    }

    @android.annotation.SuppressLint("MissingPermission") // checked at the top of the function
    private fun location(): PhoneToolResult {
        val lm = context.getSystemService(LocationManager::class.java)
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
            ?: return err("Location is turned off on this phone.")
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            return err("Location permission not granted.")
        }
        val got = AtomicReference<Location?>()
        val latch = CountDownLatch(1)
        if (Build.VERSION.SDK_INT >= 30) {
            val cancel = CancellationSignal()
            lm.getCurrentLocation(provider, cancel, context.mainExecutor) { got.set(it); latch.countDown() }
            if (!latch.await(30, TimeUnit.SECONDS)) cancel.cancel()
        } else {
            @Suppress("DEPRECATION")
            lm.requestSingleUpdate(provider, { got.set(it); latch.countDown() }, android.os.Looper.getMainLooper())
            latch.await(30, TimeUnit.SECONDS)
        }
        val loc = got.get() ?: lm.getLastKnownLocation(provider)
            ?: return err("Couldn't get a location fix (Android may block location while Hermes is in the background).")
        return ok(
            buildJsonObject {
                put("latitude", loc.latitude)
                put("longitude", loc.longitude)
                put("accuracy_m", loc.accuracy.toDouble())
                put("age_s", (System.currentTimeMillis() - loc.time) / 1000)
                put("provider", provider)
            }.toString(),
        )
    }

    /** Start an activity if we're on screen; otherwise leave a tap-to-open notification. */
    private fun launch(intent: Intent, what: String): PhoneToolResult {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (appInForeground()) {
            context.startActivity(intent)
            ok("Opened $what.")
        } else {
            postNotification("Hermes wants to open $what", "Tap to open.", intent)
            ok("Android doesn't allow opening apps from the background, so the user got a notification to tap to open $what.")
        }
    }

    private fun openUrl(url: String): PhoneToolResult {
        val uri = Uri.parse(url)
        if (uri.scheme !in setOf("http", "https", "geo", "tel", "mailto")) return err("Only http(s), geo, tel and mailto links are allowed.")
        return launch(Intent(Intent.ACTION_VIEW, uri), url)
    }

    private fun share(text: String): PhoneToolResult =
        launch(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share"), "the share sheet")

    private data class App(val label: String, val pkg: String)

    private fun launcherApps(): List<App> {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(main, 0)
            .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    private fun listApps(query: String?): PhoneToolResult {
        val apps = launcherApps().filter { query.isNullOrBlank() || it.label.contains(query, true) || it.pkg.contains(query, true) }
        return ok(buildJsonArray { apps.forEach { add(buildJsonObject { put("name", it.label); put("package", it.pkg) }) } }.toString())
    }

    private fun openApp(app: String): PhoneToolResult {
        val apps = launcherApps()
        val match = apps.firstOrNull { it.pkg == app } ?: apps.firstOrNull { it.label.equals(app, true) }
            ?: apps.firstOrNull { it.label.contains(app, true) }
            ?: return err("No installed app matches \"$app\". Use list_apps to see what's installed.")
        val intent = context.packageManager.getLaunchIntentForPackage(match.pkg) ?: return err("${match.label} can't be opened directly.")
        return launch(intent, match.label)
    }

    // ------------------------------------------------------------------ helpers

    private fun appInForeground(): Boolean {
        val am = context.getSystemService(ActivityManager::class.java)
        return am.runningAppProcesses.orEmpty().any {
            it.processName == context.packageName && it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        }
    }

    private fun <T> onMain(block: () -> T): T {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return block()
        val out = AtomicReference<Result<T>>()
        val latch = CountDownLatch(1)
        context.mainExecutor.execute { out.set(runCatching(block)); latch.countDown() }
        latch.await(10, TimeUnit.SECONDS)
        return out.get()?.getOrThrow() ?: throw IllegalStateException("main thread busy")
    }

    private fun ok(text: String) = PhoneToolResult(text, false, null, null)
    private fun err(text: String) = PhoneToolResult(text, true, null, null)

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.intOrNull ?: (this[k] as? JsonPrimitive)?.doubleOrNull?.toInt()
    private fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull

    companion object {
        const val CHANNEL_AGENT = "agent"
    }
}
