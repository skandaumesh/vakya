package com.replybot.keyboard

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.icu.text.BreakIterator
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.replybot.data.ReplyApi
import com.replybot.data.STYLES
import com.replybot.data.Store
import com.replybot.service.ChatReaderService
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The Vakya Keyboard: an ordinary keyboard with Vakya on top of the keys.
 *
 * - ✨ Reply: answers to the chat (read from the screen, a copied message, or a notification).
 * - ✍ Write: your rough words written out properly, in every style.
 * - ✓ Fix: spelling and grammar. While you type, after a pause, a corrected version is offered
 *   above the keys; tap it to use it.
 *
 * Password, email, number and incognito fields get the keys only: nothing there is read or sent.
 */
class VakyaKeyboard : InputMethodService(), SpellCheckerSession.SpellCheckerSessionListener {

    private enum class Page { LETTERS, SYMBOLS, MORE, EMOJI }
    private enum class Shift { OFF, ONCE, LOCK }
    private enum class Mode { REPLY, WRITE, FIX }

    private lateinit var store: Store
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    /** Wake-up calls to the server, apart from [io] so a sleeping server never holds up a request. */
    private val warmer = Executors.newSingleThreadExecutor()

    private var page = Page.LETTERS
    private var shift = Shift.OFF
    private var lastShiftTap = 0L
    private var lastSpaceAt = 0L
    private var lastWarm = 0L

    /** Passwords, emails, numbers, incognito: keys only. */
    private var privateField = false
    /** Grammar checks while typing (AI on, the setting on, an ordinary text box). */
    private var liveGrammar = false
    /** Spelling suggestions from the phone's spell checker. */
    private var liveSpelling = false

    // Views
    private var built = false
    private lateinit var actions: LinearLayout
    private lateinit var extra: LinearLayout
    private lateinit var corner: TextView
    private lateinit var keys: LinearLayout
    private lateinit var panel: LinearLayout
    private lateinit var panelTitle: TextView
    private lateinit var panelSub: TextView
    private lateinit var panelChips: LinearLayout
    private lateinit var panelBody: LinearLayout
    private var mode: Mode? = null
    private val letterKeys = ArrayList<Pair<TextView, String>>()
    private var shiftKey: TextView? = null

    // Grammar while typing
    private var checkedText = ""
    /** (the text it's for, the corrected text) */
    private var offeredFix: Pair<String, String>? = null
    private var fixSeq = 0
    private var panelSeq = 0

    // Spelling
    private var spell: SpellCheckerSession? = null
    private var spellWord = ""
    private var spellSuggestions: List<String> = emptyList()

    override fun onCreate() {
        super.onCreate()
        store = Store.get(this)
        spell = runCatching {
            getSystemService(TextServicesManager::class.java)?.newSpellCheckerSession(null, Locale.ENGLISH, this, true)
        }.getOrNull()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        spell?.close()
        io.shutdownNow()
        warmer.shutdownNow()
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode() = false

    // ---------- Input ----------

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.BG)
            setPadding(0, px(4), 0, px(4))
        }
        root.addView(buildStrip(), LinearLayout.LayoutParams(MATCH_PARENT, px(STRIP_DP)))
        val body = FrameLayout(this)
        keys = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel = buildPanel().apply { visibility = View.GONE }
        body.addView(keys, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        body.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, px(BODY_DP)))
        built = true
        renderKeys()
        renderStrip()
        return root
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        privateField = isPrivate(info)
        val noSuggestions = info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0
        liveSpelling = !privateField && !noSuggestions && spell != null
        liveGrammar = !privateField && !noSuggestions && store.useAi && store.keyboardGrammar
        if (!restarting) {
            checkedText = ""
            offeredFix = null
            spellSuggestions = emptyList()
            spellWord = ""
            val cls = info.inputType and InputType.TYPE_MASK_CLASS
            page = if (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME) {
                Page.SYMBOLS
            } else {
                Page.LETTERS
            }
            shift = Shift.OFF
        }
        if (!privateField && store.useAi) warm()
        if (!built) return
        closePanel()
        renderKeys()
        autoShift()
        renderStrip()
    }

    /** A free server sleeps after 15 quiet minutes and takes up to a minute to wake: start it
     *  waking as the keyboard opens, so ✨ Reply and ✍ Write answer quickly. */
    private fun warm() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastWarm < 4 * 60_000L) return
        lastWarm = now
        val api = store.api()
        warmer.execute { runCatching { api.health() } }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        main.removeCallbacks(fixLater)
        main.removeCallbacks(spellLater)
        stopRepeat()
        fixSeq++
        panelSeq++
        super.onFinishInputView(finishingInput)
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (!built) return
        autoShift()
        // A correction offered for text that has since changed is no use.
        offeredFix?.let { (forText, _) ->
            if (fieldText().trim() != forText) {
                offeredFix = null
                renderStrip()
            }
        }
        if (liveSpelling) {
            main.removeCallbacks(spellLater)
            main.postDelayed(spellLater, 120)
        }
        if (liveGrammar && !panelVisible()) {
            main.removeCallbacks(fixLater)
            // A pause after a finished word, or a longer one in the middle of a word.
            val last = currentInputConnection?.getTextBeforeCursor(1, 0)?.lastOrNull()
            main.postDelayed(fixLater, if (last == null || last.isLetterOrDigit()) 2200L else 1300L)
        }
    }

    private fun isPrivate(info: EditorInfo): Boolean {
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        if (cls != InputType.TYPE_CLASS_TEXT) return true
        if (variation in PRIVATE_TEXT) return true
        return info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
    }

    // ---------- Typing ----------

    private fun type(text: String) {
        val ic = currentInputConnection ?: return
        val upper = page == Page.LETTERS && shift != Shift.OFF
        ic.commitText(if (upper) text.uppercase() else text, 1)
        if (shift == Shift.ONCE && page == Page.LETTERS) {
            shift = Shift.OFF
            applyShift()
        }
    }

    private fun space() {
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        val before = ic.getTextBeforeCursor(2, 0)?.toString().orEmpty()
        // Two quick spaces after a word: a full stop.
        if (now - lastSpaceAt < 450 && before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
            ic.deleteSurroundingText(1, 0)
            ic.commitText(". ", 1)
            lastSpaceAt = 0
        } else {
            ic.commitText(" ", 1)
            lastSpaceAt = now
        }
    }

    private fun deleteBack(word: Boolean) {
        val ic = currentInputConnection ?: return
        if (!ic.getSelectedText(0).isNullOrEmpty()) {
            ic.commitText("", 1)
            return
        }
        val before = ic.getTextBeforeCursor(64, 0)?.toString().orEmpty()
        if (before.isEmpty()) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            return
        }
        val n = if (word) {
            val start = before.trimEnd().lastIndexOfAny(charArrayOf(' ', '\n'))
            before.length - (start + 1)
        } else {
            // A whole character as seen: an emoji with skin tone is several code units.
            val it = BreakIterator.getCharacterInstance().apply { setText(before) }
            val end = it.last()
            val start = it.previous()
            if (start == BreakIterator.DONE) 1 else end - start
        }
        ic.deleteSurroundingText(n.coerceAtLeast(1), 0)
    }

    private fun enter() {
        val ic = currentInputConnection ?: return
        val options = currentInputEditorInfo?.imeOptions ?: 0
        val action = options and EditorInfo.IME_MASK_ACTION
        if (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 &&
            action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
        ) {
            ic.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    private fun enterLabel(): String {
        val options = currentInputEditorInfo?.imeOptions ?: 0
        if (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return "⏎"
        return when (options and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEND -> "➤"
            EditorInfo.IME_ACTION_SEARCH -> "⌕"
            EditorInfo.IME_ACTION_GO -> "→"
            EditorInfo.IME_ACTION_NEXT -> "⇥"
            EditorInfo.IME_ACTION_DONE -> "✓"
            else -> "⏎"
        }
    }

    private fun onShift() {
        val now = SystemClock.uptimeMillis()
        shift = when {
            shift == Shift.LOCK -> Shift.OFF
            shift == Shift.ONCE && now - lastShiftTap < 350 -> Shift.LOCK
            shift == Shift.ONCE -> Shift.OFF
            else -> Shift.ONCE
        }
        lastShiftTap = now
        applyShift()
    }

    /** Capital at the start of a sentence, where the text box asks for it. */
    private fun autoShift() {
        if (shift == Shift.LOCK || page != Page.LETTERS) return
        val type = currentInputEditorInfo?.inputType ?: return
        val caps = currentInputConnection?.getCursorCapsMode(type) ?: 0
        val want = if (caps != 0) Shift.ONCE else Shift.OFF
        if (want != shift) {
            shift = want
            applyShift()
        }
    }

    private fun moveCursor(steps: Int) {
        repeat(abs(steps)) { sendDownUpKeyEvents(if (steps > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT) }
    }

    private fun switchKeyboard() {
        if (!switchToNextInputMethod(false)) getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
    }

    // ---------- The text box ----------

    private fun fieldText(): String {
        val ic = currentInputConnection ?: return ""
        val before = ic.getTextBeforeCursor(4000, 0) ?: ""
        val selected = ic.getSelectedText(0) ?: ""
        val after = ic.getTextAfterCursor(4000, 0) ?: ""
        return "$before$selected$after"
    }

    /** Puts [text] in the box in place of what's there. */
    private fun replaceAll(text: String) {
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        ic.finishComposingText()
        if (!ic.getSelectedText(0).isNullOrEmpty()) ic.commitText("", 1)
        val before = ic.getTextBeforeCursor(4000, 0)?.length ?: 0
        val after = ic.getTextAfterCursor(4000, 0)?.length ?: 0
        ic.deleteSurroundingText(before, after)
        ic.commitText(text, 1)
        ic.endBatchEdit()
        checkedText = text.trim()
        offeredFix = null
    }

    private fun currentWord(): String {
        val before = currentInputConnection?.getTextBeforeCursor(40, 0)?.toString() ?: return ""
        return before.takeLastWhile { it.isLetter() || it == '\'' }
    }

    // ---------- Grammar while typing ----------

    private val fixLater = Runnable { checkWhileTyping() }

    private fun checkWhileTyping() {
        if (!liveGrammar || panelVisible()) return
        val text = fieldText().trim()
        if (text == checkedText || text.length > 1500 || text.split(WHITESPACE).size < 3) return
        checkedText = text
        val my = ++fixSeq
        val api = store.api()
        io.execute {
            val result = runCatching { api.fix(text) }.getOrNull()
            main.post {
                if (my != fixSeq || result == null || !result.changed) return@post
                if (fieldText().trim() != text) return@post
                offeredFix = text to result.fixed
                renderStrip()
            }
        }
    }

    // ---------- Spelling ----------

    private val spellLater = Runnable { askSpelling() }

    private fun askSpelling() {
        val word = currentWord()
        if (word.length < 2) {
            spellWord = ""
            if (spellSuggestions.isNotEmpty()) {
                spellSuggestions = emptyList()
                renderStrip()
            }
            return
        }
        if (word == spellWord) return
        spellWord = word
        runCatching { spell?.getSentenceSuggestions(arrayOf(TextInfo(word)), 3) }
    }

    override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) = Unit

    override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
        val info = results?.firstOrNull()?.takeIf { it.suggestionsCount > 0 }?.getSuggestionsInfoAt(0)
        val typo = info != null && info.suggestionsAttributes and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO != 0
        val list = if (typo) (0 until info!!.suggestionsCount).map { info.getSuggestionAt(it) }.distinct().take(3) else emptyList()
        main.post {
            if (currentWord() != spellWord) return@post
            spellSuggestions = list
            renderStrip()
        }
    }

    private fun useSpelling(s: String) {
        val ic = currentInputConnection ?: return
        val word = currentWord()
        ic.beginBatchEdit()
        ic.deleteSurroundingText(word.length, 0)
        ic.commitText("$s ", 1)
        ic.endBatchEdit()
        spellSuggestions = emptyList()
        spellWord = ""
        renderStrip()
    }

    // ---------- ✨ Reply, ✍ Write, ✓ Fix ----------

    private fun appName(pkg: String): String =
        ChatReaderService.SUPPORTED[pkg] ?: runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString().lowercase()
        }.getOrDefault("chat")

    private fun reply(chosen: ChatSource? = null, style: String = store.style) {
        val pkg = currentInputEditorInfo?.packageName ?: return
        openPanel(Mode.REPLY, "✨ Replies", "Reading the chat…")
        if (!store.useAi) {
            showMessage("Replies need AI. Turn on \"Use AI\" in Vakya's settings.")
            return
        }
        val draft = fieldText().trim()
        val my = ++panelSeq
        io.execute {
            // Reading the screen takes a moment: off the main thread.
            val sources = ChatSources.find(this, pkg)
            main.post {
                if (my != panelSeq) return@post
                val src = chosen ?: sources.firstOrNull()
                if (src == null) {
                    showMessage(
                        "I can't see the message you're replying to. Any of these helps:\n" +
                            "• Turn on Vakya in Accessibility (it reads the open chat).\n" +
                            "• Let Friday see notifications (new messages show up here).\n" +
                            "• Copy their message, then tap ✨ Reply.\n\n" +
                            "Or type what you want to say and tap ✍ Write.",
                    )
                    return@post
                }
                panelSub.text = when (src.from) {
                    ChatSource.From.SCREEN -> "To ${src.label} · from the chat on screen"
                    ChatSource.From.COPIED -> "To the message you copied"
                    ChatSource.From.NOTIFICATIONS -> "To ${src.label} · from their latest messages"
                }
                renderReplyChips(sources, src, style)
                showLoading("Thinking of replies…")
                val contact = src.key?.let { store.contact(it) }
                val body = ReplyApi.suggestBody(
                    app = appName(pkg),
                    title = src.title ?: "Copied message",
                    messages = src.messages,
                    relationship = contact?.relationship,
                    style = style,
                    styleCardJson = store.styleCardJson,
                    examples = contact?.examples?.toList().orEmpty(),
                    memory = contact?.memory?.toList().orEmpty(),
                    draft = draft,
                    language = contact?.language,
                )
                val api = store.api()
                io.execute {
                    val result = runCatching { api.suggest(body) }
                    main.post {
                        if (my != panelSeq || mode != Mode.REPLY) return@post
                        result
                            .onSuccess { r ->
                                src.key?.let { store.applyResult(it, r) }
                                showCards(r.meaning, r.suggestions.map { it.label to it.text })
                            }
                            .onFailure { showMessage(ReplyApi.describe(it)) }
                    }
                }
            }
        }
    }

    private fun write() {
        val pkg = currentInputEditorInfo?.packageName ?: return
        val intent = fieldText().trim()
        openPanel(Mode.WRITE, "✍ Write it better", "Your words, written properly in every style")
        panelChips.removeAllViews()
        if (intent.isEmpty()) {
            showMessage("Type what you want to say in any words, even rough (\"tell him im late traffic\"), then tap ✍ Write.")
            return
        }
        if (!store.useAi) {
            showMessage("Writing needs AI. Turn on \"Use AI\" in Vakya's settings.")
            return
        }
        showLoading("Writing it in every style…")
        val my = ++panelSeq
        io.execute {
            val src = ChatSources.onScreen(pkg)
            main.post {
                if (my != panelSeq) return@post
                val contact = src?.key?.let { store.contact(it) }
                val body = ReplyApi.composeBody(
                    app = appName(pkg),
                    title = src?.title.orEmpty(),
                    messages = src?.messages.orEmpty(),
                    relationship = contact?.relationship ?: contact?.guessedRelationship,
                    styleCardJson = store.styleCardJson,
                    examples = contact?.examples?.toList().orEmpty(),
                    memory = contact?.memory?.toList().orEmpty(),
                    intent = intent.take(1000),
                    language = contact?.language,
                )
                val api = store.api()
                io.execute {
                    val result = runCatching { api.compose(body) }
                    main.post {
                        if (my != panelSeq || mode != Mode.WRITE) return@post
                        result
                            // Labelled by style ("My style", "Professional"...) or, for ideas, by the idea.
                            .onSuccess { r -> showCards(r.meaning, r.variants.map { it.label to it.text }) }
                            .onFailure { showMessage(ReplyApi.describe(it)) }
                    }
                }
            }
        }
    }

    private fun fixNow() {
        val text = fieldText().trim()
        openPanel(Mode.FIX, "✓ Grammar", "Spelling, grammar and punctuation")
        panelChips.removeAllViews()
        if (text.isEmpty()) {
            showMessage("Type your message, then tap ✓ Fix to correct its spelling and grammar.")
            return
        }
        if (!store.useAi) {
            showMessage("Checking grammar needs AI. Turn on \"Use AI\" in Vakya's settings.")
            return
        }
        showLoading("Checking…")
        val my = ++panelSeq
        val api = store.api()
        io.execute {
            val result = runCatching { api.fix(text) }
            main.post {
                if (my != panelSeq || mode != Mode.FIX) return@post
                result
                    .onSuccess { r ->
                        checkedText = text
                        if (r.changed) showCards(null, listOf("Corrected" to r.fixed, "Yours" to text))
                        else showMessage("✓ Looks good. Nothing to fix.")
                    }
                    .onFailure { showMessage(ReplyApi.describe(it)) }
            }
        }
    }

    // ---------- The strip above the keys ----------

    private fun buildStrip(): View {
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4), 0, px(4), 0)
        }
        actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(action("✨ Reply") { reply() })
            addView(action("✍ Write") { write() })
            addView(action("✓ Fix") { fixNow() })
        }
        extra = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        corner = TextView(this).apply {
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(C.MUTED)
        }
        strip.addView(actions, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        strip.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(extra, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        strip.addView(corner, LinearLayout.LayoutParams(px(42), MATCH_PARENT))
        return strip
    }

    private fun action(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 13f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(C.CYAN)
        gravity = Gravity.CENTER
        setPadding(px(10), 0, px(10), 0)
        background = pill(C.ACCENT, C.ACCENT_DOWN)
        setOnClickListener { haptic(this); onClick() }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, px(32)).apply { marginEnd = px(5) }
    }

    private fun renderStrip() {
        if (!built) return
        extra.removeAllViews()
        actions.visibility = View.VISIBLE
        for (i in 0 until actions.childCount) {
            val on = mode != null && i == mode!!.ordinal && panelVisible()
            (actions.getChildAt(i) as TextView).alpha = if (mode == null || !panelVisible() || on) 1f else 0.55f
        }
        corner.text = if (panelVisible()) "⌨" else "🌐"
        corner.setOnClickListener { haptic(corner); if (panelVisible()) closePanel() else switchKeyboard() }

        when {
            privateField -> {
                actions.visibility = View.GONE
                extra.addView(TextView(this).apply {
                    text = "🔒  Private field: Vakya doesn't read or send anything here"
                    textSize = 12.5f
                    setTextColor(C.MUTED)
                    setPadding(px(8), 0, px(8), 0)
                    gravity = Gravity.CENTER_VERTICAL
                }, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            }
            offeredFix != null && !panelVisible() -> {
                // The correction takes the whole strip: easy to see, easy to tap.
                actions.visibility = View.GONE
                val fixed = offeredFix!!.second
                extra.addView(TextView(this).apply {
                    text = "✓  $fixed"
                    textSize = 13f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(C.TEXT)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(10), 0, px(10), 0)
                    background = pill(C.FIX, C.FIX_DOWN)
                    maxWidth = resources.displayMetrics.widthPixels - px(100)
                    setOnClickListener {
                        haptic(this)
                        replaceAll(fixed)
                        renderStrip()
                    }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, px(38)))
                extra.addView(TextView(this).apply {
                    text = "✕"
                    textSize = 15f
                    setTextColor(C.MUTED)
                    gravity = Gravity.CENTER
                    setOnClickListener {
                        offeredFix = null
                        renderStrip()
                    }
                }, LinearLayout.LayoutParams(px(36), MATCH_PARENT))
            }
            spellSuggestions.isNotEmpty() && !panelVisible() -> {
                spellSuggestions.forEach { s ->
                    extra.addView(TextView(this).apply {
                        text = s
                        textSize = 14f
                        setTextColor(C.TEXT)
                        gravity = Gravity.CENTER
                        setPadding(px(12), 0, px(12), 0)
                        background = pill(C.KEY, C.KEY_DOWN)
                        setOnClickListener { haptic(this); useSpelling(s) }
                    }, LinearLayout.LayoutParams(WRAP_CONTENT, px(32)).apply { marginEnd = px(5) })
                }
            }
        }
    }

    // ---------- The results panel ----------

    private fun buildPanel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(10), px(2), px(10), px(4))
        panelTitle = TextView(this@VakyaKeyboard).apply {
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(C.TEXT)
        }
        panelSub = TextView(this@VakyaKeyboard).apply {
            textSize = 12f
            setTextColor(C.MUTED)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        panelChips = LinearLayout(this@VakyaKeyboard).apply { orientation = LinearLayout.HORIZONTAL }
        panelBody = LinearLayout(this@VakyaKeyboard).apply { orientation = LinearLayout.VERTICAL }
        addView(panelTitle)
        addView(panelSub)
        addView(HorizontalScrollView(this@VakyaKeyboard).apply {
            isHorizontalScrollBarEnabled = false
            addView(panelChips)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(ScrollView(this@VakyaKeyboard).apply {
            isVerticalScrollBarEnabled = false
            addView(panelBody)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    private fun panelVisible() = built && panel.visibility == View.VISIBLE

    private fun openPanel(m: Mode, title: String, sub: String) {
        mode = m
        main.removeCallbacks(fixLater)
        keys.visibility = View.GONE
        panel.visibility = View.VISIBLE
        panelTitle.text = title
        panelSub.text = sub
        panelChips.removeAllViews()
        panelBody.removeAllViews()
        renderStrip()
    }

    private fun closePanel() {
        if (!built) return
        panelSeq++
        mode = null
        panel.visibility = View.GONE
        keys.visibility = View.VISIBLE
        renderStrip()
    }

    private fun renderReplyChips(sources: List<ChatSource>, current: ChatSource, style: String) {
        panelChips.removeAllViews()
        if (sources.size > 1) sources.forEach { s ->
            panelChips.addView(chip(s.label.ifEmpty { "Chat" }, s == current) { reply(s, style) })
        }
        STYLES.forEach { (id, name) ->
            panelChips.addView(chip(name, id == style) {
                store.style = id
                reply(current, id)
            })
        }
    }

    private fun chip(label: String, on: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 12f
        maxLines = 1
        setTextColor(if (on) C.BG else C.BODY)
        setPadding(px(10), px(5), px(10), px(5))
        background = if (on) rounded(C.CYAN, 999) else pill(C.KEY, C.KEY_DOWN)
        setOnClickListener { haptic(this); onClick() }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { setMargins(0, px(5), px(6), px(3)) }
    }

    private fun showLoading(text: String) {
        panelBody.removeAllViews()
        val line = TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(C.MUTED)
            setPadding(0, px(14), 0, 0)
        }
        panelBody.addView(line)
        // Still waiting after a few seconds: most likely the free server waking up. Say so.
        val my = panelSeq
        main.postDelayed({
            if (my == panelSeq && line.isAttachedToWindow) {
                line.text = "$text\n\nThe Vakya server is waking up (it sleeps when nobody's used it for a while). " +
                    "This first one can take up to a minute."
            }
        }, 6000)
    }

    private fun showMessage(text: String) {
        panelBody.removeAllViews()
        panelBody.addView(TextView(this).apply {
            this.text = text
            textSize = 13.5f
            setTextColor(C.BODY)
            setLineSpacing(0f, 1.15f)
            setPadding(0, px(8), 0, 0)
        })
    }

    /** Tap a card: it goes in the text box, ready to send or edit. */
    private fun showCards(meaning: String?, cards: List<Pair<String, String>>) {
        panelBody.removeAllViews()
        meaning?.takeIf { it.isNotBlank() }?.let {
            panelSub.text = it
        }
        if (cards.isEmpty()) {
            showMessage("Nothing came back. Try again in a moment.")
            return
        }
        cards.forEach { (label, text) ->
            panelBody.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12), px(8), px(12), px(9))
                background = pill(C.KEY, C.KEY_DOWN, radius = 12)
                addView(TextView(this@VakyaKeyboard).apply {
                    this.text = label.uppercase()
                    textSize = 10f
                    letterSpacing = 0.12f
                    typeface = Typeface.MONOSPACE
                    setTextColor(C.CYAN)
                })
                addView(TextView(this@VakyaKeyboard).apply {
                    this.text = text
                    textSize = 15f
                    setTextColor(C.TEXT)
                    setLineSpacing(0f, 1.1f)
                })
                setOnClickListener {
                    haptic(this)
                    replaceAll(text)
                    closePanel()
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(6) })
        }
    }

    // ---------- Keys ----------

    private fun renderKeys() {
        if (!built) return
        keys.removeAllViews()
        letterKeys.clear()
        shiftKey = null
        if (page == Page.EMOJI) {
            keys.addView(emojiGrid(), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            keys.addView(row("ABC:1.5 SPACE:5.5 BACK:1.5", ROW_DP), LinearLayout.LayoutParams(MATCH_PARENT, px(ROW_DP)))
            return
        }
        val spec = when (page) {
            Page.LETTERS -> LETTERS
            Page.SYMBOLS -> SYMBOLS
            else -> MORE
        }
        spec.forEachIndexed { i, line ->
            val h = if (i == 0) NUMBER_ROW_DP else ROW_DP
            keys.addView(row(line, h), LinearLayout.LayoutParams(MATCH_PARENT, px(h)))
        }
        applyShift()
    }

    private fun row(spec: String, heightDp: Int): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(px(3), 0, px(3), 0)
        for (token in spec.split(" ")) {
            val (name, weight) = parse(token)
            if (name == null) {
                addView(View(this@VakyaKeyboard), LinearLayout.LayoutParams(0, MATCH_PARENT, weight))
                continue
            }
            val view = keyFor(name, small = heightDp == NUMBER_ROW_DP)
            addView(view, LinearLayout.LayoutParams(0, MATCH_PARENT, weight).apply { setMargins(px(3), px(4), px(3), px(4)) })
        }
    }

    /** "SHIFT:1.5" -> ("SHIFT", 1.5); "~0.5" -> (null, 0.5): a gap; "q" -> ("q", 1). */
    private fun parse(token: String): Pair<String?, Float> {
        if (token.length > 1 && token.startsWith("~") && token[1].isDigit()) return null to token.drop(1).toFloat()
        val m = SPECIAL.matchEntire(token) ?: return token to 1f
        return m.groupValues[1] to (m.groupValues[2].toFloatOrNull() ?: 1.5f)
    }

    private fun keyFor(name: String, small: Boolean): TextView = when (name) {
        "SHIFT" -> special("⇧") { onShift() }.also { shiftKey = it }
        "BACK" -> special("⌫").apply { setOnTouchListener(backTouch) }
        "SYM" -> special("?123", 14f) { page = Page.SYMBOLS; renderKeys() }
        "ABC" -> special("ABC", 14f) { page = Page.LETTERS; renderKeys(); autoShift() }
        "MORE" -> special("=\\<", 14f) { page = Page.MORE; renderKeys() }
        "EMOJI" -> special("☺", 20f) { page = Page.EMOJI; renderKeys() }
        "ENTER" -> special(enterLabel(), 20f) { enter() }.apply { background = keyBg(C.ENTER, C.ENTER_DOWN) }
        "SPACE" -> key("Vakya", 12f).apply {
            setTextColor(C.MUTED)
            setOnTouchListener(spaceTouch)
        }
        else -> key(name, if (small) 16f else 21f).apply {
            if (name.length == 1 && name[0].isLetter()) letterKeys += this to name
            setOnTouchListener(typeTouch(name))
        }
    }

    private fun key(label: String, size: Float) = TextView(this).apply {
        text = label
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(C.TEXT)
        includeFontPadding = false
        isSoundEffectsEnabled = false
        background = keyBg(C.KEY, C.KEY_DOWN)
    }

    private fun special(label: String, size: Float = 19f, onClick: (() -> Unit)? = null) = key(label, size).apply {
        background = keyBg(C.KEY_SPECIAL, C.KEY_DOWN)
        onClick?.let { c -> setOnClickListener { haptic(this); c() } }
    }

    private fun applyShift() {
        val upper = shift != Shift.OFF
        letterKeys.forEach { (view, letter) -> view.text = if (upper) letter.uppercase() else letter }
        shiftKey?.let {
            it.text = when (shift) { Shift.OFF -> "⇧"; Shift.ONCE -> "⬆"; Shift.LOCK -> "⇪" }
            it.setTextColor(if (shift == Shift.OFF) C.TEXT else C.CYAN)
        }
    }

    /** Characters go in as the finger comes down: quick two-thumb typing never loses a key. */
    private fun typeTouch(text: String) = View.OnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.isPressed = true
                haptic(v)
                type(text)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.isPressed = false
        }
        true
    }

    private var repeats = 0
    private val repeatBack = object : Runnable {
        override fun run() {
            repeats++
            // Held a while: whole words.
            deleteBack(word = repeats > 18)
            main.postDelayed(this, if (repeats > 18) 140L else 55L)
        }
    }

    private fun stopRepeat() = main.removeCallbacks(repeatBack)

    private val backTouch = View.OnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.isPressed = true
                haptic(v)
                deleteBack(word = false)
                repeats = 0
                main.postDelayed(repeatBack, 420)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.isPressed = false
                stopRepeat()
            }
        }
        true
    }

    /** Space: tap for a space, slide to move the cursor, hold to switch keyboards. */
    private val spaceTouch = object : View.OnTouchListener {
        var downX = 0f
        var lastX = 0f
        var moved = false
        var held = false
        val hold = Runnable {
            if (!moved) {
                held = true
                getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
            }
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    haptic(v)
                    downX = e.x
                    lastX = e.x
                    moved = false
                    held = false
                    main.postDelayed(hold, 650)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(e.x - downX) > px(16)) moved = true
                    if (moved) {
                        val step = px(11).toFloat()
                        val steps = ((e.x - lastX) / step).toInt()
                        if (steps != 0) {
                            moveCursor(steps)
                            lastX += steps * step
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    main.removeCallbacks(hold)
                    if (!moved && !held) space()
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    main.removeCallbacks(hold)
                }
            }
            return true
        }
    }

    private fun emojiGrid(): View {
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        EMOJI.chunked(8).forEach { line ->
            grid.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                line.forEach { emoji ->
                    addView(key(emoji, 24f).apply {
                        background = keyBg(C.BG, C.KEY_DOWN)
                        setOnTouchListener(typeTouch(emoji))
                    }, LinearLayout.LayoutParams(0, px(46), 1f))
                }
                repeat(8 - line.size) { addView(View(this@VakyaKeyboard), LinearLayout.LayoutParams(0, px(46), 1f)) }
            })
        }
        return ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(grid)
        }
    }

    // ---------- Look ----------

    private fun haptic(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun px(dp: Int) = (dp * resources.displayMetrics.density).roundToInt()

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        cornerRadius = px(radiusDp).toFloat()
        setColor(color)
    }

    private fun keyBg(normal: Int, pressed: Int) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), rounded(pressed, 7))
        addState(intArrayOf(), rounded(normal, 7))
    }

    private fun pill(normal: Int, pressed: Int, radius: Int = 999) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), rounded(pressed, radius))
        addState(intArrayOf(), rounded(normal, radius))
    }

    private object C {
        const val BG = 0xFF0A1220.toInt()
        const val KEY = 0xFF1C2738.toInt()
        const val KEY_SPECIAL = 0xFF131C2B.toInt()
        const val KEY_DOWN = 0xFF34496A.toInt()
        const val ENTER = 0xFF1E5A73.toInt()
        const val ENTER_DOWN = 0xFF2A7A99.toInt()
        const val TEXT = 0xFFE8F7FF.toInt()
        const val BODY = 0xFFAFC7D8.toInt()
        const val MUTED = 0xFF7F98AE.toInt()
        const val CYAN = 0xFF5CE1FF.toInt()
        const val ACCENT = 0x1F5CE1FF
        const val ACCENT_DOWN = 0x555CE1FF
        const val FIX = 0xFF14424F.toInt()
        const val FIX_DOWN = 0xFF1D6275.toInt()
    }

    companion object {
        private const val STRIP_DP = 44
        private const val NUMBER_ROW_DP = 42
        private const val ROW_DP = 52
        private const val BODY_DP = NUMBER_ROW_DP + 4 * ROW_DP

        private val WHITESPACE = Regex("\\s+")
        private val SPECIAL = Regex("^([A-Z]{3,})(?::([\\d.]+))?$")

        private val PRIVATE_TEXT = setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI,
        )

        // Five rows on every page, so the keyboard never changes height.
        private val LETTERS = listOf(
            "1 2 3 4 5 6 7 8 9 0",
            "q w e r t y u i o p",
            "~0.5 a s d f g h j k l ~0.5",
            "SHIFT:1.5 z x c v b n m BACK:1.5",
            "SYM:1.5 , EMOJI:1 SPACE:4.5 . ENTER:1.5",
        )
        private val SYMBOLS = listOf(
            "1 2 3 4 5 6 7 8 9 0",
            "@ # ₹ _ & - + ( ) /",
            "* \" ' : ; ! ? % = ~",
            "MORE:1.5 , . < > [ ] BACK:1.5",
            "ABC:1.5 , EMOJI:1 SPACE:4.5 . ENTER:1.5",
        )
        private val MORE = listOf(
            "1 2 3 4 5 6 7 8 9 0",
            "~ ` | • √ π ÷ × ¶ ∆",
            "£ € $ ¢ ^ ° { } \\ ©",
            "SYM:1.5 ® ™ ✓ … ¿ ¡ BACK:1.5",
            "ABC:1.5 , EMOJI:1 SPACE:4.5 . ENTER:1.5",
        )
        private val EMOJI = (
            "😂 ❤️ 🙏 👍 😭 😊 😍 🔥 🥰 😁 😅 🤣 😘 💯 🙌 👏 😎 🤔 😢 😡 🥺 😴 🤗 😇 " +
                "😉 😋 🤩 🥳 😱 🙄 😬 🤝 👌 ✌️ 🤞 💪 👋 🎉 🎂 🎁 ✨ ⭐ 🌹 💐 ☕ 🍕 🍰 🏏 " +
                "⚽ 🎵 📞 📍 ⏰ 💤 ✅ ❌ ⚠️ 💔 💕 💙 💚 💛 🖤 🤍 😐 😶 🤐 😷 🤒 🤦 🤷 🙈 " +
                "🙃 😜 😝 😤 😳 🥲 😌 🫶 👀 💀"
            ).split(" ")
    }
}
