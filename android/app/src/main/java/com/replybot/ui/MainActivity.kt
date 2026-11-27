package com.replybot.ui

import android.app.Activity
import android.content.pm.PackageManager
import android.Manifest
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.replybot.R
import com.replybot.bank.ReplyBank
import com.replybot.data.CHAT_APPS
import com.replybot.data.RELATIONSHIPS
import com.replybot.data.SLURS
import com.replybot.data.ReplyApi
import com.replybot.data.Store
import com.replybot.importer.ChatExportParser
import com.replybot.service.ChatReaderService
import com.replybot.jarvis.JarvisService
import com.replybot.jarvis.NotificationWatcher
import com.replybot.jarvis.NotificationLog
import com.replybot.jarvis.Habits
import com.replybot.service.PanelTheme
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Setup and settings: turn the assistant on, server, style, and per-contact notes. */
class MainActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var store: Store

    private lateinit var serviceStatus: TextView
    private lateinit var keyboardStatus: TextView
    private lateinit var jarvisToggle: CheckBox
    private lateinit var fridayAccess: TextView
    /** For "Hear her": made on first use (loading the voice takes a moment). */
    private lateinit var factsBox: LinearLayout
    private var talkAfterPermission = false
    private lateinit var restrictedHelp: LinearLayout
    private lateinit var serverStatus: TextView
    private lateinit var styleSummary: TextView
    private lateinit var rebuildButton: Button
    private lateinit var bankStatus: TextView
    private lateinit var styleStatus: TextView
    private lateinit var contactsBox: LinearLayout

    private fun px(dp: Int) = (dp * resources.displayMetrics.density).roundToInt()

    /** Light or dark colours, following the phone's dark-mode setting. */
    /** Friday's dark look, shared with the Command Center. */
    private val c = Palette.BRAND

    /** Instrument Serif, the OneZeroLabs website's heading font. */
    private val serif: Typeface by lazy { resources.getFont(R.font.instrument_serif) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store.get(this)
        maybeRunJarvisTest(intent)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(20), px(16), px(36))
        }
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            background = GradientDrawable().apply {
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                colors = intArrayOf(c.bgTop, c.bgBottom)
            }
            addView(col)
        })

        // Top Header
        val headerCard = glassCard().apply {
            val headerRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val logoView = ImageView(this@MainActivity).apply {
                setImageResource(R.mipmap.ic_launcher)
                setPadding(px(4), px(4), px(4), px(4))
                background = GradientDrawable().apply {
                    cornerRadius = px(16).toFloat()
                    setColor(c.inset)
                    setStroke(px(1), c.cardStroke)
                }
                layoutParams = LinearLayout.LayoutParams(px(56), px(56)).apply { rightMargin = px(16) }
            }
            val titleCol = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = "Vakya"
                    textSize = 38f
                    typeface = serif
                    setTextColor(c.text)
                    includeFontPadding = false
                })
                addView(TextView(this@MainActivity).apply {
                    text = "AI REPLY ASSISTANT · BY ONEZEROLABS"
                    textSize = 10.5f
                    letterSpacing = 0.14f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(c.badgeText)
                    setPadding(0, px(4), 0, 0)
                })
            }
            headerRow.addView(logoView)
            headerRow.addView(titleCol)
            addView(headerRow)
            addView(TextView(this@MainActivity).apply {
                text = "Reply suggestions in your own style, right inside your chats."
                textSize = 15f
                setTextColor(c.body)
                setLineSpacing(0f, 1.15f)
                setPadding(0, px(14), 0, 0)
            })
        }
        col.addView(headerCard)

        // 1. The Vakya Keyboard: replies, write-it-better and grammar fixes, in any app.
        val keyboardCard = glassCard().apply {
            addView(cardHeading("Vakya Keyboard", "01 KEYBOARD"))
            addView(text(
                "Type with Vakya in any app. ✨ Reply suggests answers to the chat, ✍ Write turns your rough words " +
                    "into a proper message in every style, ✓ Fix corrects spelling and grammar, and while you type it " +
                    "offers the corrected sentence above the keys: tap it to use it.",
                14f,
            ))
            keyboardStatus = text("", 14f, bold = true).apply { setPadding(0, px(10), 0, 0) }
            addView(keyboardStatus)
            addView(glassButton("1. Turn on Vakya Keyboard", primary = true) { turnOnKeyboard() })
            addView(glassButton("2. Switch to Vakya Keyboard", primary = false) {
                getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
            })
            addView(glassCheckBox("Check grammar as I type (after a pause; never in password or private fields)", store.keyboardGrammar) {
                store.keyboardGrammar = it
            })
            addView(glassCheckBox("Also show the round ✨ bubble in chats (needs Accessibility)", store.chatBubble) {
                store.chatBubble = it
            })
        }
        col.addView(keyboardCard)

        // 2. Accessibility: optional for replies (better ✨ Reply), needed for Friday.
        val card1 = glassCard().apply {
            addView(cardHeading("Read the open chat", "OPTIONAL · ACCESSIBILITY"))
            serviceStatus = text("", 14f)
            addView(serviceStatus)
            addView(glassButton("Turn on in Accessibility settings", primary = true) { showDisclosure() })
            // Android 13+ greys out Accessibility for apps installed from an APK file
            // ("Restricted setting") until the user allows it in the app's info page.
            restrictedHelp = glassInset().apply {
                addView(text("Switch greyed out, or it says \"Restricted setting\"?", 14f, bold = true))
                addView(text(
                    "Android blocks this for apps installed from a file until you allow it:\n" +
                        "1. Tap \"Open Vakya's app info\" below.\n" +
                        "2. Tap ⋮ (top right) → \"Allow restricted settings\" and confirm with your PIN or fingerprint.\n" +
                        "3. Come back and tap \"Turn on in Accessibility settings\" again.\n\n" +
                        "No \"Allow restricted settings\" in the ⋮ menu? Try switching Vakya on in Accessibility once " +
                        "first (so the \"Restricted setting\" message appears), then look again.",
                    13f, muted = true,
                ))
                addView(glassButton("Open Vakya's app info", primary = false) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                })
            }
            addView(restrictedHelp)
        }
        col.addView(card1)

        // Hey Friday: the voice assistant (named Jarvis in the code).
        val jarvisCard = glassCard().apply {
            addView(cardHeading("Hey Friday", "VOICE"))
            addView(text(
                "Say \"Hey Friday\", then what you need. In a chat: \"tell him I'll be ten minutes late\", " +
                    "\"what did she say?\", \"what should I reply?\", \"roast him\". Anywhere: \"set an alarm for 6\", " +
                    "\"remind me in 20 minutes to call Amma\", \"open Instagram\", \"call Amma\", " +
                    "\"message Rahul I'm on my way\", \"play Kesariya\", \"turn on the flashlight\", " +
                    "\"add milk to my list\", or ask anything. After it answers, just keep talking; say \"thanks\" when you're done. " +
                    "With the switches below she can also tell you \"any new messages?\", \"what did Rahul send?\" and " +
                    "\"how long was I on Instagram today?\". " +
                    "Friday only sends a message after asking you and hearing \"yes\".",
                14f,
            ))
            jarvisToggle = glassCheckBox("Listen for \"Hey Friday\"", store.jarvisOn) { checked ->
                if (checked) turnOnJarvis() else turnOffJarvis()
            }
            addView(jarvisToggle)
            addView(glassButton("Allow contacts (for \"call Amma\", \"message Rahul\")", primary = false) {
                requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE), REQUEST_CONTACTS)
            })
            addView(glassButton("Let Friday open apps", primary = false) {
                // "Display over other apps" lets Friday open an app from the background; vivo,
                // Xiaomi and Oppo also have their own background pop-up switch in the app's info.
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    toast("Turn on \"Allow display over other apps\" for Vakya")
                } else {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                    toast("Also allow \"Display pop-up windows while running in the background\" if your phone has it")
                }
            })
            addView(text("Friday's voice is chosen in the Command Center (Her voice).", 13f, muted = true))
            addView(glassButton("Keep Friday on when the phone is locked", primary = false) { keepFridayOn() })
            addView(glassButton("Let Friday see notifications", primary = false) { askNotificationAccess() })
            addView(glassCheckBox("Tell me when a message comes (\"Message from Rahul. Shall I read it?\")", store.announceMessages) { checked ->
                store.announceMessages = checked
                if (checked && !NotificationWatcher.allowed(this@MainActivity)) askNotificationAccess()
            })
            addView(glassButton("Let Friday learn my day (app usage)", primary = false) { askUsageAccess() })
            fridayAccess = text("", 13f, muted = true)
            addView(fridayAccess)
            addView(glassButton("Test \"Hey Friday\" (say it 3 times)", primary = false) {
                if (micAllowed() && store.jarvisOn) JarvisService.start(this@MainActivity, JarvisService.ACTION_CHECK)
                else toast("Turn on \"Listen for Hey Friday\" first.")
            })
            addView(glassButton("Talk to Friday now", primary = false) {
                if (micAllowed()) JarvisService.start(this@MainActivity, JarvisService.ACTION_TALK)
                else askForMic(talkAfter = true)
            })
            addView(text(
                "Listening for \"Hey Friday\" happens on this phone: nothing is sent until you say it. " +
                    "Then the next few seconds go to Groq to turn into text, and on to the Vakya server. " +
                    "A notification shows while Friday listens, and it uses some battery. " +
                    "With the phone locked she still listens and answers, controls music and reads your messages; " +
                    "to open an app she asks you to unlock first. " +
                    "Wake word and voice by sherpa-onnx; voice: \"Jenny (Dioco)\".",
                12f, muted = true,
            ))
        }
        col.addView(jarvisCard)

        // What Friday knows about the user: everything she keeps, deletable.
        val aboutCard = glassCard().apply {
            addView(cardHeading("What Friday knows", "ABOUT YOU"))
            addView(text(
                "Tell her things like \"my name is Skanda\", \"I work at OneZeroLabs\" or \"remember I go to the gym at 6\", " +
                    "and she keeps them here, on this phone, to answer like someone who knows you. " +
                    "Say \"forget that\", or long-press one to delete it.",
                14f,
            ))
            factsBox = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            addView(factsBox)
            val factInput = glassInput("Add one yourself, e.g. Name: Skanda")
            addView(factInput)
            addView(glassButton("Add", primary = false) {
                val fact = factInput.text.toString().trim()
                if (fact.isNotEmpty()) {
                    store.updateProfile(listOf(fact))
                    factInput.setText("")
                    renderFriday()
                }
            })
            addView(text("Clear what Friday saw in notifications", 13f).apply {
                setTextColor(c.link)
                setPadding(0, px(12), 0, px(4))
                setOnClickListener {
                    NotificationLog.get(this@MainActivity).clear()
                    toast("Cleared. Friday keeps only notifications that come from now on.")
                }
            })
        }
        col.addView(aboutCard)

        // Privacy, right where people decide to switch Vakya on. Every line must stay true:
        // check the server's logging, the accessibility scope and the AI providers before editing.
        val privacyCard = glassCard().apply {
            addView(cardHeading("Your chats stay yours", "PRIVACY"))
            addView(text(
                "• Nobody at Vakya reads your chats. The server writes your replies and forgets the messages " +
                    "straight away: it never saves or logs them. The code is public, so anyone can check: " +
                    "github.com/skandaumesh/vakya\n\n" +
                    "• Vakya's bubble only works in the chat apps you tick below (WhatsApp, until you choose). " +
                    "It never reads any other app's screen: not your bank, photos or passwords.\n\n" +
                    "• It reads a chat only when you tap the bubble, and it never sends a message for you. " +
                    "(With \"Learn from messages I send\" on, it also keeps what you send, on this phone only.)\n\n" +
                    "• Your style, saved replies and notes stay on this phone. They aren't backed up anywhere, and " +
                    "uninstalling Vakya deletes them.\n\n" +
                    "• To write replies, the messages on screen go to an AI service: Groq, or Google Gemini for " +
                    "Kannada-English chats and when Groq is busy. Gemini is Google's free tier, so Google may use " +
                    "what it receives to improve its products, and people at Google may review it. Add your own " +
                    "Groq key below and your chats never go to Google.\n\n" +
                    "• Hey Friday (if you switch it on) listens for her name on this phone only. What you say " +
                    "after it goes to Groq to become text, then to the Vakya server, and isn't kept. " +
                    "For calls and messages it looks names up in your contacts on this phone; contacts are never sent anywhere. " +
                    "When you ask her to play a song, scroll, tap a button or flip a switch, she looks at that app's screen " +
                    "(or Quick Settings) just then to press it; nothing from it is saved or sent.\n\n" +
                    "• Friday sees your screen only when you ask (\"what's on my screen?\", holding the floating orb, or when " +
                    "a tap she tried didn't work): then a screenshot and the screen's words go to the AI with your question, and " +
                    "\"SEEING SCREEN\" shows while she looks. Nothing is saved. Banking and password screens come out black.\n\n" +
                    "• What Friday remembers (about you, tasks, routines, your recent talks with her) stays on this phone. " +
                    "Only the few items that match a question go to the AI. Export or delete all of it in the Command Center.\n\n" +
                    "• If you let Friday see notifications, she keeps the last day of them on this phone (never OTPs or " +
                    "codes), and they go to the AI only when you ask her about your messages. With \"Learn my day\" she " +
                    "adds up your app-usage times on this phone, and they go to the AI only when you ask about your day. " +
                    "What she knows about you is listed in the app, and you can delete any of it.\n\n" +
                    "• Don't use Vakya on chats with OTPs, passwords or bank details.",
                14f,
            ))
        }
        col.addView(privacyCard)

        // Which chat apps Vakya works in. Android is told to send it nothing from the rest.
        val appsCard = glassCard().apply {
            addView(cardHeading("Apps Vakya works in", "YOUR CHOICE"))
            addView(text(
                "Tick only the apps you want help in. Android won't let Vakya see the others at all. " +
                    "Vakya can never be turned on outside these chat apps.",
                13f, muted = true,
            ))
            val chosen = store.enabledApps.toMutableSet()
            CHAT_APPS.forEach { (pkg, name) ->
                addView(glassCheckBox(name, pkg in chosen) { checked ->
                    if (checked) chosen += pkg else chosen -= pkg
                    store.enabledApps = chosen.toSet()
                    ChatReaderService.running?.applyAppChoice()
                })
            }
        }
        col.addView(appsCard)

        // How the reply panel looks: a swatch per background, drawn in its own colours.
        val lookCard = glassCard().apply {
            addView(cardHeading("Panel background", "LOOK"))
            addView(text("How the reply panel looks in your chats. Auto follows your phone's dark mode.", 13f, muted = true))
            val swatches = mutableListOf<Pair<String, TextView>>()
            fun mark() = swatches.forEach { (value, view) ->
                val t = PanelTheme.resolve(value, night = false)
                val picked = value == store.panelTheme
                view.background = GradientDrawable().apply {
                    cornerRadius = px(14).toFloat()
                    setColor(t.bg)
                    setStroke(px(if (picked) 3 else 1), if (picked) c.primary else t.border)
                }
                view.text = if (picked) "✓ ${view.tag}" else view.tag as String
            }
            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            PanelTheme.CHOICES.forEach { (value, label) ->
                val swatch = TextView(this@MainActivity).apply {
                    tag = label
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(PanelTheme.resolve(value, night = false).fg)
                    gravity = Gravity.CENTER
                    setPadding(px(16), px(18), px(16), px(18))
                    setOnClickListener {
                        store.panelTheme = value
                        mark()
                        toast("Panel background: $label")
                    }
                }
                swatches += value to swatch
                row.addView(swatch, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = px(8) })
            }
            mark()
            addView(HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(6) })
            addView(text(
                "In a chat, drag the round Vakya bubble anywhere it doesn't get in your way. It remembers the spot.",
                13f, muted = true,
            ))
            addView(glassButton("Reset bubble position", primary = false) {
                store.bubbleOffset = 0 to 0
                toast("The bubble is back above the message box.")
            })
        }
        col.addView(lookCard)

        // 2. Server Card
        val card2 = glassCard().apply {
            addView(cardHeading("Server Connection", "02 BACKEND"))
            val url = glassInput("Server address (http://localhost:8000)", isUri = true).apply {
                setText(store.serverUrl)
            }
            val key = glassInput("App key (optional)", isPassword = true).apply {
                setText(store.appKey.orEmpty())
            }
            val groqKey = glassInput("Your own Groq key (optional)", isPassword = true).apply {
                setText(store.ownGroqKey.orEmpty())
            }
            serverStatus = text("", 13f, muted = true)
            addView(url)
            addView(key)
            addView(groqKey)
            addView(text(
                "Optional: a free key from console.groq.com/keys gives you unlimited AI replies on your own quota. Without it, you share the free daily replies.",
                12f, muted = true,
            ))
            addView(glassButton("Save and test", primary = true) {
                store.serverUrl = url.text.toString()
                store.appKey = key.text.toString()
                store.ownGroqKey = groqKey.text.toString()
                testServer()
            })
            addView(serverStatus)
        }
        col.addView(card2)

        // 3. Style Card
        val card3 = glassCard().apply {
            addView(cardHeading("Your Texting Style", "03 PERSONALIZATION"))
            val summaryInset = glassInset()
            styleSummary = text("", 14f)
            summaryInset.addView(styleSummary)
            addView(summaryInset)
            addView(text(
                "In WhatsApp, open a chat with someone you text a lot, then ⋮ → More → Export chat → Without media. Save the file and import it here.",
                13f, muted = true,
            ))
            addView(glassButton("Import a WhatsApp chat", primary = true) { pickExport() })
            rebuildButton = glassButton("", primary = false) { buildStyle() }
            addView(rebuildButton)
            styleStatus = text("", 14f).apply { visibility = android.view.View.GONE }
            addView(styleStatus)
            bankStatus = text("", 13f, muted = true)
            addView(bankStatus)
            addView(glassButton("Clear reply bank", primary = false) {
                AlertDialog.Builder(this@MainActivity)
                    .setMessage("Forget all your saved replies? Style and contact notes stay.")
                    .setPositiveButton("Clear") { _, _ -> ReplyBank.get(this@MainActivity).clear(); renderStyle() }
                    .setNegativeButton("Cancel", null)
                    .show()
            })
            addView(glassCheckBox(
                "Use AI for new messages (off = fully offline)",
                store.useAi,
            ) { checked -> store.useAi = checked })
            addView(glassCheckBox(
                "Learn from messages I send",
                store.learnFromSent,
            ) { checked -> store.learnFromSent = checked })
            addView(glassCheckBox(
                "Look at photos and stickers",
                store.seeMedia,
            ) { checked -> store.seeMedia = checked })
        }
        col.addView(card3)

        // 4. Contacts Card
        val card4 = glassCard().apply {
            addView(cardHeading("What Vakya Remembers", "04 KNOWLEDGE"))
            contactsBox = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            addView(contactsBox)
        }
        col.addView(card4)
    }

    override fun onResume() {
        super.onResume()
        render()
        // Jarvis can only start listening while Vakya is open (Android's rule for the microphone),
        // so this brings it back after a restart.
        if (store.jarvisOn && micAllowed() && !JarvisService.running) JarvisService.start(this)
        jarvisToggle.isChecked = store.jarvisOn && micAllowed()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    private fun render() {
        val on = serviceEnabled()
        serviceStatus.text = if (on) {
            "✅ On. The keyboard's ✨ Reply reads the chat on screen, and Friday can see and use your phone."
        } else {
            "Off. The keyboard still works: ✨ Reply uses your message notifications or a message you copy. " +
                "Turn this on for the best replies (it reads the open chat), and for Friday."
        }
        renderKeyboard()
        restrictedHelp.visibility = if (!on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) View.VISIBLE else View.GONE
        renderFriday()
        renderStyle()
        renderContacts()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Back from the keyboard picker (no onResume for a dialog).
        if (hasFocus) renderKeyboard()
    }

    /** 0: not turned on, 1: on but another keyboard is in use, 2: in use. */
    private fun keyboardState(): Int {
        val imm = getSystemService(InputMethodManager::class.java) ?: return 0
        val id = imm.enabledInputMethodList.firstOrNull { it.packageName == packageName }?.id ?: return 0
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        return if (current == id) 2 else 1
    }

    private fun renderKeyboard() {
        if (!::keyboardStatus.isInitialized) return
        keyboardStatus.text = when (keyboardState()) {
            0 -> "Off. Tap 1, switch on \"Vakya Keyboard\", then come back here."
            1 -> "On, but another keyboard is in use. Tap 2 and pick Vakya Keyboard."
            else -> "✅ In use. Open any chat and start typing."
        }
    }

    /** What the keyboard sends and when, before Android's own warning about keyboards. */
    private fun turnOnKeyboard() {
        AlertDialog.Builder(this)
            .setTitle("How the Vakya Keyboard uses your typing")
            .setMessage(R.string.keyboard_disclosure)
            .setPositiveButton("Continue") { _, _ -> startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun serviceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val me = ComponentName(this, ChatReaderService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    /** Prominent disclosure, required before sending the user to the Accessibility settings. */
    private fun showDisclosure() {
        AlertDialog.Builder(this)
            .setTitle("How Vakya uses Accessibility")
            .setMessage(R.string.disclosure)
            .setPositiveButton("Agree and continue") { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun testServer() {
        serverStatus.text = "Testing…"
        val api = store.api()
        io.execute {
            val result = runCatching { api.health() }
            main.post {
                serverStatus.text = result.fold(
                    onSuccess = { ok -> if (ok) "✅ Connected" else "Server answered, but not as expected." },
                    onFailure = { ReplyApi.describe(it) },
                )
            }
        }
    }

    // ---------- Style ----------

    private fun renderStyle() {
        val card = store.styleCardJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        styleSummary.text = if (card == null) {
            "No style yet. Until you import a chat, replies use a plain, natural texting style."
        } else {
            val traits = card.getJSONObject("traits")
            val fillers = traits.optJSONArray("fillers")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty().filterNot { SLURS.containsMatchIn(it) }
            buildString {
                append(traits.optString("summary").replace(SLURS, "").replace(Regex("""\s{2,}"""), " "))
                append("\n\nLanguage: ").append(traits.optString("language_mix"))
                if (fillers.isNotEmpty()) append("\nWords you use: ").append(fillers.joinToString(", "))
            }
        }
        val n = store.poolSize()
        rebuildButton.text = "Rebuild my style from $n messages"
        rebuildButton.isEnabled = n >= 5
        bankStatus.text = "Reply bank: ${ReplyBank.get(this).size()} of your own replies, kept on this phone. " +
            "Close matches are suggested instantly without AI."
    }

    private fun pickExport() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_EXPORT)
    }

    @Deprecated("Activity result API needs androidx; the framework callback is fine here.")
    // ---------- Jarvis ----------

    private fun micAllowed() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun askForMic(talkAfter: Boolean = false) {
        talkAfterPermission = talkAfter
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        requestPermissions(wanted.toTypedArray(), REQUEST_MIC)
    }

    private fun turnOnJarvis() {
        if (!micAllowed()) {
            askForMic()
            return
        }
        store.jarvisOn = true
        JarvisService.start(this)
        toast("Friday is listening. Say \"Hey Friday\".")
    }

    private fun renderFriday() {
        val notifications = NotificationWatcher.allowed(this)
        val usage = Habits.allowed(this)
        fridayAccess.text = "Notifications: ${if (notifications) "✅ on" else "off"}    ·    Your day: ${if (usage) "✅ on" else "off"}"
        factsBox.removeAllViews()
        val facts = store.profile
        if (facts.isEmpty()) factsBox.addView(text("Nothing yet.", 13f, muted = true))
        facts.forEach { fact ->
            factsBox.addView(text("• $fact", 14f).apply {
                setOnLongClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setMessage("Forget \"$fact\"?")
                        .setPositiveButton("Forget") { _, _ -> store.updateProfile(emptyList(), listOf(fact)); renderFriday() }
                        .setNegativeButton("Cancel", null)
                        .show()
                    true
                }
            })
        }
    }

    /** Battery savers (vivo, Xiaomi, Oppo...) stop background apps after a while: ask to leave Vakya alone. */
    private fun keepFridayOn() {
        val power = getSystemService(android.os.PowerManager::class.java)
        if (power?.isIgnoringBatteryOptimizations(packageName) != true) {
            val asked = runCatching {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }.isSuccess
            if (asked) return
        }
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        toast("Battery → set Vakya to \"Unrestricted\" (on vivo: allow \"High background power consumption\").")
    }

    /** Prominent disclosure, then Android's Notification access page. */
    private fun askNotificationAccess() {
        if (NotificationWatcher.allowed(this)) {
            toast("Friday can already see notifications. Switch it off in Settings → Notification access.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Let Friday see notifications?")
            .setMessage(
                "Friday will see the notifications on this phone (messages, emails, missed calls), so you can ask " +
                    "\"any new messages?\" and she can tell you when one comes.\n\n" +
                    "She keeps the last day of them on this phone only, and never keeps OTPs or codes. " +
                    "They go to the AI only when you ask her about your messages. You can switch this off any time."
            )
            .setPositiveButton("Agree and continue") { _, _ ->
                val me = ComponentName(this, NotificationWatcher::class.java).flattenToString()
                val direct = if (Build.VERSION.SDK_INT >= 30) {
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, me)
                } else null
                val opened = direct != null && runCatching { startActivity(direct) }.isSuccess
                if (!opened) startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                toast("Turn on Vakya. If it says \"Restricted setting\", allow restricted settings for Vakya first (App info → ⋮).")
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun askUsageAccess() {
        if (Habits.allowed(this)) {
            toast("Friday can already see your app usage. Switch it off in Settings → Usage access.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Let Friday learn your day?")
            .setMessage(
                "Friday will see which apps you use, when, and for how long (Android's screen-time numbers, " +
                    "nothing inside the apps), so you can ask \"how long was I on Instagram today?\" or " +
                    "\"what do I usually do at night?\".\n\nIt's worked out on this phone, and goes to the AI only " +
                    "when you ask her about your day."
            )
            .setPositiveButton("Agree and continue") { _, _ ->
                runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                toast("Find Vakya and turn on \"Permit usage access\".")
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun turnOffJarvis() {
        store.jarvisOn = false
        JarvisService.stop(this)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CONTACTS) {
            val ok = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
            toast(if (ok) "Friday can call and message your contacts now." else "Without contacts, Friday can only call numbers you say.")
            return
        }
        if (requestCode != REQUEST_MIC) return
        if (micAllowed()) {
            if (talkAfterPermission) JarvisService.start(this, JarvisService.ACTION_TALK) else turnOnJarvis()
        } else {
            jarvisToggle.isChecked = false
            toast("Friday needs the microphone to hear you.")
        }
    }

    /** Self-test from a computer: adb push a WAV to Android/data/<app>/files, then open Vakya with jarvis_test=<name>. */
    private fun maybeRunJarvisTest(intent: Intent?) {
        val file = intent?.getStringExtra("jarvis_test") ?: return
        intent.removeExtra("jarvis_test")
        if (micAllowed()) JarvisService.start(this, JarvisService.ACTION_TEST, file)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        maybeRunJarvisTest(intent)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQUEST_EXPORT && resultCode == RESULT_OK && uri != null) importExport(uri)
    }

    private fun importExport(uri: Uri) {
        val fileName = displayName(uri)
        setStatus("⏳ Reading the chat…", ok = null)
        io.execute {
            val raw = runCatching {
                contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull().orEmpty()
            val messages = ChatExportParser.parse(raw)
            val contact = fileName?.let(ChatExportParser::contactFromFilename)
            main.post {
                if (messages.isEmpty()) {
                    setStatus("❌ That doesn't look like a WhatsApp chat export. Export it with \"Without media\" and pick the .txt file.", ok = false)
                    renderStyle()
                    return@post
                }
                val me = ChatExportParser.guessMe(messages, contact)
                if (me != null) finishImport(messages, me, contact) else askWhoIsMe(messages, contact)
            }
        }
    }

    private fun askWhoIsMe(messages: List<ChatExportParser.Message>, contact: String?) {
        val names = ChatExportParser.senders(messages).take(12)
        AlertDialog.Builder(this)
            .setTitle("Which one is you?")
            .setItems(names.toTypedArray()) { _, i -> finishImport(messages, names[i], contact) }
            .setOnCancelListener { renderStyle() }
            .show()
    }

    private fun finishImport(messages: List<ChatExportParser.Message>, me: String, contact: String?) {
        val mine = messages.filter { it.sender == me }.map { it.text }
        if (mine.size < 5) {
            setStatus("❌ Only ${mine.size} messages from $me. Pick a chat where you've written more.", ok = false)
            renderStyle()
            return
        }
        val title = contact ?: ChatExportParser.senders(messages).firstOrNull { it != me } ?: "Imported chat"
        val key = Store.key("com.whatsapp", title)
        store.addImported(key, mine)
        val pairs = ChatExportParser.replyPairs(messages, me)
        ReplyBank.get(this).add(pairs.map { (said, replied) -> ReplyBank.Entry(said, replied, key) })
        toast("Imported ${mine.size} of your messages and ${pairs.size} replies with $title")
        renderContacts()
        renderStyle()
        buildStyle(prefix = "✅ Imported ${mine.size} of your messages and ${pairs.size} replies with $title\n")
    }

    private fun buildStyle(prefix: String = "") {
        val sample = store.poolSnapshot().takeLast(300)
        if (sample.size < 5) {
            setStatus("❌ Need at least 5 of your messages. Import a chat first.", ok = false)
            return
        }
        setStatus("$prefix⏳ Learning your style from ${sample.size} messages… (a few seconds)", ok = null)
        rebuildButton.isEnabled = false
        val api = store.api()
        io.execute {
            val result = runCatching { api.styleCard(sample) }
            main.post {
                result
                    .onSuccess {
                        store.setStyleCard(it)
                        val time = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date())
                        setStatus("$prefix✅ Style updated from ${sample.size} messages at $time", ok = true)
                        toast("Style updated ✅")
                    }
                    .onFailure { setStatus("$prefix❌ Couldn't update your style: ${ReplyApi.describe(it)}", ok = false) }
                renderStyle()
            }
        }
    }

    /** One clear line saying what the last import/rebuild did (null = in progress). */
    private fun setStatus(message: String, ok: Boolean?) {
        styleStatus.text = message
        styleStatus.setTextColor(
            when (ok) {
                true -> c.success
                false -> c.error
                null -> c.muted
            },
        )
        styleStatus.visibility = android.view.View.VISIBLE
    }

    // ---------- Contacts ----------

    private fun renderContacts() {
        contactsBox.removeAllViews()
        val contacts = store.contacts()
        if (contacts.isEmpty()) {
            contactsBox.addView(text("Nothing yet. Relationships and notes appear here as you use Vakya.", 13f, muted = true))
            return
        }
        contacts.forEach { (key, contact) ->
            val contactCard = glassInset().apply {
                addView(text("${Store.appName(key)} · ${Store.title(key)}", 15f, bold = true))
                val rel = contact.relationship ?: contact.guessedRelationship?.let { "$it (guessed)" } ?: "not set"
                addView(text("Relationship: $rel  ·  change", 14f).apply {
                    setTextColor(c.link)
                    setOnClickListener { chooseRelationship(key) }
                })
                if (contact.memory.isEmpty()) {
                    addView(text("No notes yet", 13f, muted = true))
                }
                contact.memory.forEach { item ->
                    addView(text("• $item", 14f).apply {
                        setOnLongClickListener {
                            AlertDialog.Builder(this@MainActivity)
                                .setMessage("Forget \"$item\"?")
                                .setPositiveButton("Forget") { _, _ -> store.removeMemory(key, item); renderContacts() }
                                .setNegativeButton("Cancel", null)
                                .show()
                            true
                        }
                    })
                }
                addView(text("${contact.examples.size} of your messages saved as style examples  ·  forget this chat", 12f, muted = true).apply {
                    setOnClickListener {
                        AlertDialog.Builder(this@MainActivity)
                            .setMessage("Forget everything about ${Store.title(key)}?")
                            .setPositiveButton("Forget") { _, _ -> store.forget(key); renderContacts() }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                })
            }
            contactsBox.addView(contactCard)
        }
        contactsBox.addView(text("Long-press a note to delete it.", 12f, muted = true).apply { setPadding(0, px(8), 0, 0) })
    }

    private fun chooseRelationship(key: String) {
        val options = RELATIONSHIPS + "let Vakya guess"
        AlertDialog.Builder(this)
            .setTitle(Store.title(key))
            .setItems(options.toTypedArray()) { _, i ->
                store.setRelationship(key, RELATIONSHIPS.getOrNull(i))
                renderContacts()
            }
            .show()
    }

    // ---------- Small view helpers ----------

    private fun displayName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    /** White card: generous radius, hairline border, soft navy-tinted shadow. */
    private fun glassCard() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(20), px(20), px(20), px(20))
        background = GradientDrawable().apply {
            cornerRadius = px(24).toFloat()
            setColor(c.card)
            setStroke(px(1), c.cardStroke)
        }
        elevation = px(2).toFloat()
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            outlineSpotShadowColor = 0x330E1A33
            outlineAmbientShadowColor = 0x1A0E1A33
        }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = px(16)
        }
    }

    private fun glassInset() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(14), px(14), px(14), px(14))
        background = GradientDrawable().apply {
            cornerRadius = px(16).toFloat()
            setColor(c.inset)
            setStroke(px(1), c.insetStroke)
        }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = px(8)
            bottomMargin = px(8)
        }
    }

    private fun glassInput(hintText: String, isPassword: Boolean = false, isUri: Boolean = false) = EditText(this).apply {
        hint = hintText
        setHintTextColor(c.hint)
        setTextColor(c.text)
        textSize = 15f
        isSingleLine = true
        if (isPassword) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            typeface = Typeface.DEFAULT  // Android switches password fields to monospace
        } else if (isUri) {
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        setPadding(px(16), px(14), px(16), px(14))
        background = GradientDrawable().apply {
            cornerRadius = px(14).toFloat()
            setColor(c.input)
            setStroke(px(1), c.inputStroke)
        }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = px(8)
            bottomMargin = px(4)
        }
    }

    /** Navy pill (primary) or navy-outlined pill (secondary), flat like the website's buttons. */
    private fun glassButton(label: String, primary: Boolean = true, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (primary) 0xFFFFFFFF.toInt() else c.secondaryText)
        stateListAnimator = null
        setPadding(px(18), px(14), px(18), px(14))
        background = GradientDrawable().apply {
            cornerRadius = px(999).toFloat()
            if (primary) {
                setColor(c.primary)
            } else {
                setColor(c.secondary)
                setStroke(px(1), c.secondaryStroke)
            }
        }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = px(10)
        }
    }

    /** Gold badge ("01 ASSISTANT") above a serif title, as on onezerolabs.in. */
    private fun cardHeading(title: String, badgeText: String? = null) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, 0, 0, px(10))
        if (badgeText != null) {
            addView(TextView(this@MainActivity).apply {
                text = badgeText.uppercase()
                textSize = 10.5f
                letterSpacing = 0.14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(c.badgeText)
                setPadding(px(10), px(4), px(10), px(4))
                background = GradientDrawable().apply {
                    cornerRadius = px(999).toFloat()
                    setColor(c.badge)
                }
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    bottomMargin = px(8)
                }
            })
        }
        addView(TextView(this@MainActivity).apply {
            text = title
            textSize = 27f
            typeface = serif
            setTextColor(c.text)
        })
    }

    private fun glassCheckBox(label: String, checked: Boolean, onChecked: (Boolean) -> Unit) = CheckBox(this).apply {
        text = label
        textSize = 14f
        setTextColor(c.body)
        buttonTintList = android.content.res.ColorStateList.valueOf(c.primary)
        isChecked = checked
        setPadding(px(8), px(8), px(8), px(8))
        setOnCheckedChangeListener { _, isChecked -> onChecked(isChecked) }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = px(4)
        }
    }

    private fun text(value: String, size: Float, bold: Boolean = false, muted: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(if (muted) c.muted else c.text)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, px(4), 0, px(4))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        private const val REQUEST_EXPORT = 1
        private const val REQUEST_MIC = 2
        private const val REQUEST_CONTACTS = 3
    }
}

/** The settings screen's colours: Friday's dark look. */
private class Palette(
    val bgTop: Int, val bgBottom: Int,
    val text: Int, val body: Int, val muted: Int, val hint: Int,
    val accent: Int, val link: Int, val badge: Int, val badgeText: Int,
    val card: Int, val cardStroke: Int, val inset: Int, val insetStroke: Int,
    val input: Int, val inputStroke: Int,
    val primary: Int, val secondary: Int, val secondaryStroke: Int, val secondaryText: Int,
    val success: Int, val error: Int,
) {
    companion object {
        /** Friday's dark look: navy-black glass, cyan accents (same as the Command Center). */
        val BRAND = Palette(
            bgTop = 0xFF030712.toInt(), bgBottom = 0xFF071A2E.toInt(),
            text = 0xFFE8F7FF.toInt(), body = 0xFFAFC7D8.toInt(), muted = 0xFF6B8AA3.toInt(), hint = 0xFF4F6B82.toInt(),
            accent = 0xFF5CE1FF.toInt(), link = 0xFF5CE1FF.toInt(),
            badge = 0x1A5CE1FF, badgeText = 0xFF5CE1FF.toInt(),
            card = 0xB30B1A30.toInt(), cardStroke = 0x335CE1FF,
            inset = 0x66102540, insetStroke = 0x225CE1FF,
            input = 0x260B2A48, inputStroke = 0x445CE1FF,
            primary = 0xFF0C6A8A.toInt(), secondary = 0x1A5CE1FF,
            secondaryStroke = 0x665CE1FF, secondaryText = 0xFF5CE1FF.toInt(),
            success = 0xFF34D399.toInt(), error = 0xFFF87171.toInt(),
        )
    }
}
