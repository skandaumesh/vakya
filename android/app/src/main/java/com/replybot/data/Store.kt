package com.replybot.data

import com.replybot.BuildConfig
import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * On-device state: settings in SharedPreferences, everything about the user's
 * chats (style card, per-contact memory and examples) in one private JSON file.
 * Shared by the activity and the accessibility service (same process).
 */
class Store private constructor(private val file: File, private val prefs: SharedPreferences) {

    private val contacts = LinkedHashMap<String, ContactRecord>()

    /** The user's own messages from imports and sends, for (re)building the style card. */
    private val pool = ArrayList<String>()

    var styleCardJson: String? = null
        @Synchronized get
        private set

    var serverUrl: String
        get() = prefs.getString("server_url", DEFAULT_URL) ?: DEFAULT_URL
        set(v) = prefs.edit().putString("server_url", v.trim()).apply()

    /** The user's own key, else the one built into release builds (so friends needn't type it). */
    var appKey: String?
        get() = prefs.getString("app_key", null)?.takeIf { it.isNotBlank() }
            ?: BuildConfig.APP_KEY.takeIf { it.isNotBlank() }
        set(v) = prefs.edit().putString("app_key", v?.trim()).apply()

    /** Optional: the user's own free Groq key, for unlimited AI replies on their own quota. */
    var ownGroqKey: String?
        get() = prefs.getString("own_groq_key", null)?.takeIf { it.isNotBlank() }
        set(v) = prefs.edit().putString("own_groq_key", v?.trim()).apply()

    /** Random id for this phone, so the server can share the free AI fairly between phones. */
    val deviceId: String
        get() = prefs.getString("device_id", null) ?: java.util.UUID.randomUUID().toString().also {
            prefs.edit().putString("device_id", it).apply()
        }

    fun api() = ReplyApi(serverUrl, appKey, deviceId, ownGroqKey)

    /**
     * The chat apps Vakya works in, picked by the user (package names). Android is told to
     * send Vakya nothing from the others. Default: WhatsApp only.
     */
    var enabledApps: Set<String>
        get() = prefs.getStringSet("enabled_apps", null)?.toSet() ?: DEFAULT_APPS
        set(v) = prefs.edit().putStringSet("enabled_apps", v).apply()

    /**
     * Where the user dragged the bubble, in pixels from its usual spot (just above the right
     * end of the message box). Relative to the box, so it follows it when the keyboard opens.
     */
    var bubbleOffset: Pair<Int, Int>
        get() = prefs.getInt("bubble_dx", 0) to prefs.getInt("bubble_dy", 0)
        set(v) = prefs.edit().putInt("bubble_dx", v.first).putInt("bubble_dy", v.second).apply()

    /** Jarvis's to-do list ("add milk to my list"), on this phone only. */
    val notes: List<String>
        get() = runCatching { JSONArray(prefs.getString("jarvis_notes", "[]")).strings() }.getOrDefault(emptyList())

    fun addNote(note: String) {
        if (note.isBlank()) return
        prefs.edit().putString("jarvis_notes", JSONArray((notes + note.trim()).takeLast(30)).toString()).apply()
    }

    fun clearNotes() = prefs.edit().remove("jarvis_notes").apply()

    /** What Friday knows about the user ("Name: Skanda", "Gym at 6 am"), on this phone only. */
    val profile: List<String>
        get() = runCatching { JSONArray(prefs.getString("friday_profile", "[]")).strings() }.getOrDefault(emptyList())

    fun updateProfile(add: List<String>, remove: List<String> = emptyList()) {
        val drop = remove.map { it.trim().lowercase() }.toSet()
        val kept = profile.filter { it.trim().lowercase() !in drop }.toMutableList()
        add.map { it.trim() }.filter { it.isNotEmpty() }.forEach { fact ->
            if (kept.none { it.equals(fact, ignoreCase = true) }) kept += fact.take(160)
        }
        prefs.edit().putString("friday_profile", JSONArray(kept.takeLast(80)).toString()).apply()
    }

    /** Friday's voice: "natural" (a human-sounding voice made by the server, see [naturalVoice]),
     *  "jenny" (Irish, made on the phone, works offline) or "phone" (the phone's own text-to-speech). */
    var fridayVoice: String
        get() = prefs.getString("friday_voice", "natural") ?: "natural"
        set(v) = prefs.edit().putString("friday_voice", v).apply()

    /** Which natural voice: diana, hannah, autumn (women) or austin, daniel, troy (men). */
    var naturalVoice: String
        get() = prefs.getString("friday_natural_voice", "diana") ?: "diana"
        set(v) = prefs.edit().putString("friday_natural_voice", v).apply()

    /** Friday says when a personal message arrives: "Message from Rahul on WhatsApp. Shall I read it?" */
    var announceMessages: Boolean
        get() = prefs.getBoolean("friday_announce", false)
        set(v) = prefs.edit().putBoolean("friday_announce", v).apply()

    /** The floating Friday orb over other apps (tap to talk, hold to have her look at the screen). */
    var floatingFriday: Boolean
        get() = prefs.getBoolean("friday_floating", false)
        set(v) = prefs.edit().putBoolean("friday_floating", v).apply()

    /** Where the user left the floating orb, in pixels (-1: not moved yet). */
    var floatingPos: Pair<Int, Int>
        get() = prefs.getInt("friday_floating_x", -1) to prefs.getInt("friday_floating_y", -1)
        set(v) = prefs.edit().putInt("friday_floating_x", v.first).putInt("friday_floating_y", v.second).apply()

    /** On "Hey Friday" and a pause, Friday says "How can I help you, boss?" before listening. */
    var fridayGreeting: Boolean
        get() = prefs.getBoolean("friday_greeting", true)
        set(v) = prefs.edit().putBoolean("friday_greeting", v).apply()

    /** Proactive Friday: each one is off until the user switches it on in the Command Center. */
    var morningBriefing: Boolean
        get() = prefs.getBoolean("friday_morning", false)
        set(v) = prefs.edit().putBoolean("friday_morning", v).apply()

    /** Minutes after midnight. */
    var morningAt: Int
        get() = prefs.getInt("friday_morning_at", 7 * 60 + 30)
        set(v) = prefs.edit().putInt("friday_morning_at", v).apply()

    var eveningSummary: Boolean
        get() = prefs.getBoolean("friday_evening", false)
        set(v) = prefs.edit().putBoolean("friday_evening", v).apply()

    var eveningAt: Int
        get() = prefs.getInt("friday_evening_at", 21 * 60)
        set(v) = prefs.edit().putInt("friday_evening_at", v).apply()

    /** "Battery's at 15 percent, boss. Want battery saver?" */
    var batteryAlerts: Boolean
        get() = prefs.getBoolean("friday_battery_alerts", true)
        set(v) = prefs.edit().putBoolean("friday_battery_alerts", v).apply()

    /** "Design review in ten minutes, boss." (needs calendar access) */
    var calendarAlerts: Boolean
        get() = prefs.getBoolean("friday_calendar_alerts", true)
        set(v) = prefs.edit().putBoolean("friday_calendar_alerts", v).apply()

    /** Says reminders when they're due ("Reminder, boss: pay the rent."). */
    var taskAlerts: Boolean
        get() = prefs.getBoolean("friday_task_alerts", true)
        set(v) = prefs.edit().putBoolean("friday_task_alerts", v).apply()

    /** "Hey Friday" is switched on (the listening service runs while this is true). */
    var jarvisOn: Boolean
        get() = prefs.getBoolean("jarvis_on", false)
        set(v) = prefs.edit().putBoolean("jarvis_on", v).apply()

    /** Background of the chat panel: auto, white, navy, black, rose, mint or glass. */
    var panelTheme: String
        get() = prefs.getString("panel_theme", "auto") ?: "auto"
        set(v) = prefs.edit().putString("panel_theme", v).apply()

    var style: String
        get() = prefs.getString("style", "mine")?.takeIf { s -> STYLES.any { it.first == s } } ?: "mine"  // e.g. old "friendly"
        set(v) = prefs.edit().putString("style", v).apply()

    var learnFromSent: Boolean
        get() = prefs.getBoolean("learn_from_sent", true)
        set(v) = prefs.edit().putBoolean("learn_from_sent", v).apply()

    /** Off = fully offline: reply bank + built-in quick replies, no server, nothing leaves the phone. */
    var useAi: Boolean
        get() = prefs.getBoolean("use_ai", true)
        set(v) = prefs.edit().putBoolean("use_ai", v).apply()

    /** Vakya Keyboard: offer a corrected version above the keys after a pause in typing. */
    var keyboardGrammar: Boolean
        get() = prefs.getBoolean("keyboard_grammar", true)
        set(v) = prefs.edit().putBoolean("keyboard_grammar", v).apply()

    /** The round ✨ bubble over chats (Accessibility). Off by default: the keyboard does replies now. */
    var chatBubble: Boolean
        get() = prefs.getBoolean("chat_bubble", false)
        set(v) = prefs.edit().putBoolean("chat_bubble", v).apply()

    /** Send a small crop of the newest photo/sticker so the AI can see what it shows. */
    var seeMedia: Boolean
        get() = prefs.getBoolean("see_media", true)
        set(v) = prefs.edit().putBoolean("see_media", v).apply()

    var isDarkMode: Boolean
        get() = prefs.getBoolean("dark_mode", false)
        set(v) = prefs.edit().putBoolean("dark_mode", v).apply()

    @Synchronized
    fun contact(key: String): ContactRecord = contacts.getOrPut(key) { ContactRecord() }

    @Synchronized
    fun contacts(): List<Pair<String, ContactRecord>> = contacts.map { it.key to it.value }

    @Synchronized
    fun poolSize(): Int = pool.size

    @Synchronized
    fun poolSnapshot(): List<String> = pool.toList()

    @Synchronized
    fun recordSent(key: String, text: String) {
        contact(key).examples.addCapped(text, MAX_EXAMPLES)
        pool.addCapped(text, MAX_POOL)
        save()
    }

    @Synchronized
    fun addImported(key: String, mine: List<String>) {
        val c = contact(key)
        mine.filter { it.split(' ').size >= 2 }.takeLast(MAX_EXAMPLES).forEach { c.examples.addCapped(it, MAX_EXAMPLES) }
        mine.forEach { pool.addCapped(it, MAX_POOL) }
        save()
    }

    @Synchronized
    fun applyResult(key: String, r: SuggestResult) {
        val c = contact(key)
        c.guessedRelationship = r.relationshipGuess.takeIf { it != "unknown" }
        c.memory.removeAll(r.memoryResolve.toSet())
        r.memoryAdd.filter { it !in c.memory }.forEach { c.memory.addCapped(it, MAX_MEMORY) }
        save()
    }

    @Synchronized
    fun setRelationship(key: String, relationship: String?) {
        contact(key).relationship = relationship
        save()
    }

    /** [language] "auto" (or null) follows the chat. */
    @Synchronized
    fun setLanguage(key: String, language: String?) {
        contact(key).language = language?.takeIf { it != "auto" }
        save()
    }

    @Synchronized
    fun removeMemory(key: String, item: String) {
        contact(key).memory.remove(item)
        save()
    }

    @Synchronized
    fun forget(key: String) {
        contacts.remove(key)
        save()
    }

    @Synchronized
    fun setStyleCard(json: String) {
        styleCardJson = json
        save()
    }

    private fun MutableList<String>.addCapped(item: String, cap: Int) {
        add(item)
        while (size > cap) removeAt(0)
    }

    private fun save() {
        val json = JSONObject()
            .put("style_card", styleCardJson?.let { JSONObject(it) })
            .put("pool", JSONArray(pool))
            .put("contacts", JSONObject().also { all ->
                contacts.forEach { (key, c) ->
                    all.put(key, JSONObject()
                        .put("relationship", c.relationship)
                        .put("guessed_relationship", c.guessedRelationship)
                        .put("memory", JSONArray(c.memory))
                        .put("examples", JSONArray(c.examples))
                        .put("language", c.language))
                }
            })
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    private fun load() {
        if (!file.exists()) return
        val json = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return
        styleCardJson = json.optJSONObject("style_card")?.toString()
        json.optJSONArray("pool")?.let { pool.addAll(it.strings()) }
        val all = json.optJSONObject("contacts") ?: return
        all.keys().forEach { key ->
            val c = all.getJSONObject(key)
            contacts[key] = ContactRecord(
                relationship = c.optStringOrNull("relationship"),
                guessedRelationship = c.optStringOrNull("guessed_relationship"),
                memory = c.optJSONArray("memory")?.strings()?.toMutableList() ?: mutableListOf(),
                examples = c.optJSONArray("examples")?.strings()?.toMutableList() ?: mutableListOf(),
                language = c.optStringOrNull("language"),
            )
        }
    }

    companion object {
        /** Release builds: the hosted server; debug builds: this laptop over USB (adb reverse). */
        val DEFAULT_URL: String = BuildConfig.DEFAULT_SERVER_URL
        private const val MAX_EXAMPLES = 20
        private const val MAX_POOL = 500
        private const val MAX_MEMORY = 30

        @Volatile
        private var instance: Store? = null

        fun get(context: Context): Store = instance ?: synchronized(this) {
            instance ?: Store(
                File(context.applicationContext.filesDir, "replybot.json"),
                context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE),
            ).also {
                it.load()
                instance = it
            }
        }

        fun key(pkg: String, title: String) = "$pkg|$title"

        fun appName(key: String): String = when (key.substringBefore('|')) {
            "com.whatsapp" -> "WhatsApp"
            "com.whatsapp.w4b" -> "WhatsApp Business"
            "org.telegram.messenger" -> "Telegram"
            "com.instagram.android" -> "Instagram"
            "com.google.android.apps.messaging" -> "Messages"
            else -> key.substringBefore('|')
        }

        fun title(key: String): String = key.substringAfter('|')
    }
}

internal fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

internal fun JSONObject.optStringOrNull(name: String): String? =
    if (isNull(name)) null else optString(name).takeIf { it.isNotEmpty() }
