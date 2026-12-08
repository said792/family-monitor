package com.family.monitor

import android.accessibilityservice.AccessibilityService
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

/**
 * رصد التصفح والبحث من شريط العنوان في أي متصفح (الوضع العادي والخفي)
 * + رصد البحث من شريط بحث جوجل (الويدجت على سطح المكتب)
 * + رصد رسائل واتساب وماسنجر الصادرة بدقة دون التقاط النصوص التلميحية أو اليوزرنيم.
 */
class UrlAccessibilityService : AccessibilityService() {

    companion object {
        private val SEARCH_KEYS = listOf("q", "query", "search_query", "text", "wd", "k", "p", "s")
        private val SEARCH_HOSTS = listOf(
            "google.", "bing.com", "duckduckgo.com", "search.yahoo", "yandex.", "youtube.",
            "baidu.com", "ecosia.org", "startpage.com", "ask.com"
        )
        private val NOISE_PREFIXES = listOf(
            "chrome://", "about:", "edge://", "browser://", "chrome-native://",
            "javascript:", "data:", "file://", "content://", "view-source:",
            "intent:", "market://", "about:blank"
        )
        private val ADDRESS_ID_HINTS = listOf("url", "address", "location", "search_box", "searchbox", "omnibox", "search_plate")
        private val INCOGNITO_HINTS = listOf("incognito", "خفي", "تخفي", "private browsing", "تصفح خاص")

        // ---------- رصد الصادرة في واتساب وماسنجر ----------
        private val SEND_HINTS = listOf("إرسال", "ارسال", "send", "إرسال الرسالة")
        private val CHAT_NAME_ID_HINTS = listOf(
            "conversation_contact_name", "conversation_title", "toolbar_title",
            "contact_name", "chat_title", "thread_title", "action_bar_title"
        )
        private val PLACEHOLDER_HINTS = setOf(
            "مراسلة", "رسالة", "اكتب رسالة", "message", "type a message", "aa", "chat", "بحث", "search"
        )

        private var lastUrl = ""
        private var lastAt = 0L

        // حالة الصادرة
        private var composingText = ""
        private var lastComposingAt = 0L
        private var lastSentText = ""
        private var lastSentAt = 0L
        private var lastChatName = ""

        // حالة رصد شاشات فيسبوك
        private var lastFbTitle = ""
        private var lastFbAt = 0L
        private var lastFbHeading = ""
        private var lastFbTextAt = 0L

        private var lastWinTitle = ""
        private var lastWinTitleAt = 0L
        private var lastSearchText = ""
        private var lastSearchAt = 0L

        @Volatile
        var serviceConnected = false
    }

    private val handler = Handler(Looper.getMainLooper())
    private val capture = Runnable { doCapture() }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return

        if (Config.isFinancialApp(pkg)) {
            if (!Guardian.isAutoMode(this)) Guardian.disarmAndRecord(this, "فتح تطبيق مالي: $pkg")
            return
        }

        if (Config.isWhatsApp(pkg)) {
            handleComposerCapture(pkg, event, "WHATSAPP")
            return
        }

        if (Config.isMessenger(pkg)) {
            handleComposerCapture(pkg, event, "MESSENGER")
            handleFacebookScreenText(pkg, event)
            handleInAppSearch(pkg, event)
            return
        }

        if (Config.isFacebook(pkg)) {
            handleFacebookEvent(pkg, event)
            handleFacebookScreenText(pkg, event)
            handleInAppSearch(pkg, event)
            return
        }

        if (Config.isSearchableApp(pkg)) {
            handleInAppSearch(pkg, event)
            return
        }

        if (!Config.isBrowser(pkg)) return
        val t = event.eventType

        // دعم الكتابة المباشرة في شريط بحث جوجل (الويدجت)
        if (t == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && pkg.contains("googlequicksearchbox")) {
            val src = event.source
            if (src != null && src.isEditable) {
                val txt = (src.text?.toString() ?: event.text?.joinToString("") ?: "").trim()
                if (txt.length in 2..120 && !isHintText(txt) && !txt.contains("googlequicksearchbox")) {
                    handler.removeCallbacks(capture)
                    handler.postDelayed(capture, 900)
                }
            }
        }

        if (t != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            t != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return

        if (t == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val title = event.text?.firstOrNull { s -> !s.isNullOrBlank() && s.length <= 120 }
                ?.toString()?.trim().orEmpty()
            val looksClass = title.contains('.') && !title.contains(' ')
            if (title.isNotBlank() && !looksClass &&
                NOISE_PREFIXES.none { title.lowercase().startsWith(it) }
            ) {
                lastWinTitle = title
                lastWinTitleAt = System.currentTimeMillis()
            }
        }

        handler.removeCallbacks(capture)
        handler.postDelayed(capture, 600)
    }

    // ---------- رصد رسائل واتساب وماسنجر الصادرة ----------

    private fun isHintText(t: String): Boolean {
        val s = t.trim().lowercase()
        return s.isEmpty() || s in PLACEHOLDER_HINTS
    }

    private fun handleComposerCapture(pkg: String, event: AccessibilityEvent, msgType: String) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val src = event.source
                val isEdit = src?.isEditable == true ||
                    src?.className?.toString()?.contains("EditText", ignoreCase = true) == true ||
                    event.className?.toString()?.contains("EditText", ignoreCase = true) == true
                if (!isEdit) return

                val txt = (src?.text?.toString() ?: event.text?.joinToString("") ?: "").trim()
                if (isHintText(txt)) {
                    maybeRecordClearedComposer(pkg, msgType)
                    return
                }
                if (txt.length <= 10_000) {
                    composingText = txt
                    lastComposingAt = System.currentTimeMillis()
                    if (lastChatName.isBlank()) {
                        readChatName().takeIf { it.isNotBlank() }?.let { lastChatName = it }
                    }
                }
            }

            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                if (!isWhatsAppSendAction(event)) return

                val visibleText = readWhatsAppComposerText()
                val text = if (!isHintText(visibleText)) visibleText else composingText
                val finalTxt = text.trim()
                if (isHintText(finalTxt)) return

                readChatName().takeIf { it.isNotBlank() }?.let { lastChatName = it }
                recordOutgoing(pkg, finalTxt, msgType)
            }

            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                readChatName().takeIf { it.isNotBlank() }?.let { lastChatName = it }
                composingText = ""
            }
        }
    }

    private fun maybeRecordClearedComposer(pkg: String, msgType: String) {
        if (isHintText(composingText)) return
        if (lastChatName.isBlank()) {
            readChatName().takeIf { it.isNotBlank() }?.let { lastChatName = it }
        }
        if (lastChatName.isBlank()) return
        if (System.currentTimeMillis() - lastComposingAt > 5_000L) return
        recordOutgoing(pkg, composingText, msgType)
    }

    private fun recordOutgoing(pkg: String, text: String, msgType: String) {
        val t = text.trim()
        if (isHintText(t)) return
        val now = System.currentTimeMillis()
        if (t == lastSentText && now - lastSentAt < 2_500L) return
        lastSentText = t
        lastSentAt = now
        composingText = ""

        val json = JSONObject()
            .put("type", msgType)
            .put("direction", "OUTGOING")
            .put("title", lastChatName.ifBlank { "محادثة غير محددة" })
            .put("app", if (msgType == "MESSENGER") fbName(pkg) else whatsAppName(pkg))
            .put("packageName", pkg)
            .put("meta", JSONObject().put("text", t))
        EventStore.addEvent(applicationContext, json)
    }

    private fun isWhatsAppSendAction(event: AccessibilityEvent): Boolean {
        val direct = event.contentDescription?.toString().orEmpty()
        if (containsSendHint(direct)) return true

        val original = event.source
        var node: AccessibilityNodeInfo? = original
        var depth = 0
        while (node != null && depth < 4) {
            val description = node.contentDescription?.toString().orEmpty()
            val text = node.text?.toString().orEmpty()
            val viewId = node.viewIdResourceName?.lowercase().orEmpty()
            if (containsSendHint(description) || containsSendHint(text)) return true
            if (viewId.contains("send") || viewId.contains("send_button") ||
                viewId.contains("send_message")
            ) return true

            node = node.parent
            depth++
        }
        try { original?.recycle() } catch (_: Exception) {}
        return false
    }

    private fun containsSendHint(value: String): Boolean {
        if (value.isBlank() || value.length > 80) return false
        return SEND_HINTS.any { value.contains(it, ignoreCase = true) }
    }

    private fun readWhatsAppComposerText(): String {
        try {
            val root = rootInActiveWindow ?: return ""
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.add(root)
            var scanned = 0
            var best = ""
            var bestById = ""

            while (stack.isNotEmpty() && scanned < 500) {
                val node = stack.removeFirst()
                scanned++
                val cls = node.className?.toString().orEmpty()
                val id = node.viewIdResourceName?.lowercase().orEmpty()
                val value = node.text?.toString()?.trim().orEmpty()
                val isEditor = node.isEditable || cls.contains("EditText", ignoreCase = true)

                if (isEditor && value.length <= 10_000 && !isHintText(value)) {
                    if (value.length > best.length) best = value
                    val looksLikeComposer = listOf(
                        "entry", "input", "message", "chat_input", "conversation"
                    ).any { id.contains(it) }
                    if (looksLikeComposer && value.length >= bestById.length) bestById = value
                }

                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { stack.add(it) }
                }
            }
            return bestById.ifBlank { best }
        } catch (_: Exception) {
            return ""
        }
    }

    /** قراءة اسم صاحب المحادثة الحقيقي وتجاهل أي @username أو حالات الاتصال تماماً */
    private fun readChatName(): String {
        try {
            val root = rootInActiveWindow ?: return ""
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.add(root)
            var n = 0
            while (stack.isNotEmpty() && n < 250) {
                val node = stack.removeFirst()
                n++
                val id = node.viewIdResourceName?.lowercase() ?: ""
                val cls = node.className?.toString() ?: ""
                val txt = node.text?.toString()?.trim() ?: ""
                if (txt.isNotBlank() && txt.length <= 60 && cls.contains("TextView") &&
                    CHAT_NAME_ID_HINTS.any { id.contains(it) }
                ) {
                    if (!txt.startsWith("@") &&
                        !txt.contains("@") &&
                        !txt.contains("متصل", true) &&
                        !txt.contains("online", true) &&
                        !txt.contains("يكتب", true) &&
                        !txt.contains("typing", true) &&
                        !txt.contains("آخر ظهور", true) &&
                        !txt.contains("انقر هنا", true)
                    ) {
                        return txt
                    }
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let { stack.add(it) }
            }
        } catch (_: Exception) {}
        return ""
    }

    private fun whatsAppName(pkg: String): String = when (pkg.lowercase()) {
        "com.whatsapp" -> "WhatsApp"
        "com.whatsapp.w4b" -> "WhatsApp Business"
        else -> if (pkg.contains("gb", true)) "GBWhatsApp" else "WhatsApp"
    }

    // ---------- رصد محتوى فيسبوك ----------

    private fun handleFacebookEvent(pkg: String, event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val cls = event.className?.toString() ?: return
        val lower = cls.lowercase()

        val title: String
        val screen: String
        when {
            lower.contains("reel") -> { title = "الريلز — فيسبوك"; screen = "reels" }
            lower.contains("video") || lower.contains("watch") -> { title = "مشاهدة فيديو — فيسبوك"; screen = "video" }
            lower.contains("browser") || lower.contains("webview") -> {
                val page = event.text?.firstOrNull { t -> !t.isNullOrBlank() && t.length <= 120 }?.toString()?.trim()
                title = if (!page.isNullOrEmpty()) page else "رابط خارجي داخل فيسبوك"
                screen = "link"
            }
            else -> return
        }
        if (title.length < 3) return

        val now = System.currentTimeMillis()
        if (title == lastFbTitle && now - lastFbAt < 30_000) return
        lastFbTitle = title
        lastFbAt = now

        val json = org.json.JSONObject()
            .put("type", "MEDIA")
            .put("title", title.take(120))
            .put("app", fbName(pkg))
            .put("packageName", pkg)
            .put("meta", org.json.JSONObject().put("screen", screen))
        EventStore.addEvent(applicationContext, json)
    }

    private fun fbName(pkg: String): String = when (pkg.lowercase()) {
        "com.facebook.katana" -> "فيسبوك"
        "com.facebook.lite" -> "فيسبوك لايت"
        "com.facebook.orca" -> "ماسنجر"
        "com.facebook.mlite" -> "Messenger Lite"
        else -> "فيسبوك"
    }

    private fun handleFacebookScreenText(pkg: String, event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return
        handler.removeCallbacks(fbTextCapture)
        handler.postDelayed(fbTextCapture, 1_500)
    }

    private val fbTextCapture = Runnable { captureFacebookScreenText() }

    private val FB_NAV_LABELS = setOf(
        "الرئيسية", "الفيديو", "الأسواق", "المجموعات", "الإشعارات", "القائمة",
        "الملف الشخصي", "الأصدقاء", "الريلاكس", "الحالات", "Chat", "Chats",
        "Home", "Video", "Videos", "Marketplace", "Groups", "Notifications",
        "Menu", "Reels", "Watch", "Profile", "Friends", "Gaming", "Feed", "Search",
        "فيسبوك", "Facebook", "Messenger", "ماسنجر", "Stories", "Reels and short videos"
    )

    private fun captureFacebookScreenText() {
        try {
            val root = rootInActiveWindow ?: return
            val pkgName = root.packageName?.toString() ?: return
            if (!Config.isFacebook(pkgName) && !Config.isMessenger(pkgName)) return
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.add(root)
            var scanned = 0
            var heading = ""
            while (stack.isNotEmpty() && scanned < 150 && heading.isEmpty()) {
                val node = stack.removeFirst()
                scanned++
                val cls = node.className?.toString().orEmpty()
                val txt = node.text?.toString()?.trim().orEmpty()
                if (txt.length in 3..80 && cls.contains("TextView") &&
                    !FB_NAV_LABELS.any { txt.equals(it, ignoreCase = true) } &&
                    !txt.contains(":") &&
                    !txt.matches(Regex(".*\d+.*"))) {
                    heading = txt
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let { stack.add(it) }
            }
            if (heading.isBlank()) return
            val now = System.currentTimeMillis()
            if (heading == lastFbHeading && now - lastFbTextAt < 60_000L) return
            if (now - lastFbTextAt < 12_000L) return
            lastFbHeading = heading
            lastFbTextAt = now
            EventStore.addEvent(
                applicationContext,
                org.json.JSONObject()
                    .put("type", "MEDIA")
                    .put("title", "${fbName(pkgName)}: ${heading.take(80)}")
                    .put("app", fbName(pkgName))
                    .put("packageName", pkgName)
                    .put("meta", org.json.JSONObject().put("screen", "screen"))
            )
        } catch (_: Exception) {}
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceConnected = true
        handler.postDelayed(capture, 700)
        handler.postDelayed(capture, 2200)
    }

    override fun onInterrupt() {}

    // ---------- البحث داخل التطبيقات ----------

    private fun handleInAppSearch(pkg: String, event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return
        val src = event.source ?: return
        if (!src.isEditable) return
        val id = src.viewIdResourceName?.lowercase() ?: ""
        if (!id.contains("search")) return
        val txt = (src.text?.toString() ?: event.text?.joinToString("") ?: "").trim()
        if (txt.length < 2 || txt.length > 120 || isHintText(txt)) return
        val now = System.currentTimeMillis()
        if (txt == lastSearchText && now - lastSearchAt < 30_000) return
        lastSearchText = txt
        lastSearchAt = now
        try {
            EventStore.addEvent(
                applicationContext,
                JSONObject()
                    .put("type", "SEARCH")
                    .put("title", txt)
                    .put("url", "")
                    .put("app", inAppSearchName(pkg))
                    .put("packageName", pkg)
            )
        } catch (_: Exception) {}
    }

    private fun inAppSearchName(pkg: String): String = when (pkg.lowercase()) {
        "com.google.android.youtube" -> "يوتيوب"
        "com.google.android.apps.youtube.music" -> "يوتيوب ميوزك"
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill" -> "تيك توك"
        "com.instagram.android" -> "إنستجرام"
        "com.facebook.katana" -> "فيسبوك"
        "com.facebook.lite" -> "فيسبوك لايت"
        "com.facebook.orca" -> "ماسنجر"
        "com.facebook.mlite" -> "Messenger Lite"
        "com.snapchat.android" -> "سناب شات"
        "com.twitter.android" -> "إكس (تويتر)"
        "com.pinterest" -> "بينتريست"
        else -> pkg.substringAfterLast('.').ifBlank { "تطبيق" }
    }

    override fun onDestroy() {
        serviceConnected = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun doCapture() {
        val pkg = rootInActiveWindow?.packageName?.toString() ?: return
        if (!Config.isBrowser(pkg)) return

        val incognito = windowHasIncognitoHint(pkg)
        val addressText = readAddressBar(pkg, rootInActiveWindow ?: return) ?: return
        val trimmed = addressText.trim()
        if (trimmed.isEmpty() || trimmed.length > 2000 || isHintText(trimmed)) return

        // تجاهل أسماء الحزم التقنية أو النصوص التلميحية لشريط جوجل
        val lowered = trimmed.lowercase()
        if (NOISE_PREFIXES.any { lowered.startsWith(it) }) return
        if (lowered.contains("googlequicksearchbox") || lowered == "بحث" || lowered == "search" || lowered == "ابحث هنا" || lowered == "search or type url") return

        val sameAsLast = trimmed == lastUrl
        if (sameAsLast && System.currentTimeMillis() - lastAt < 60_000) return

        val now = System.currentTimeMillis()
        lastUrl = trimmed
        lastAt = now

        val isUrl = lowered.startsWith("http") || Regex("^[\w-]+(\.[\w-]+)+.*").matches(trimmed)
        val json = JSONObject().put("packageName", pkg).put("app", browserName(pkg))
        if (incognito) json.put("incognito", true)

        if (!isUrl) {
            json.put("type", "SEARCH").put("title", trimmed).put("url", "")
        } else {
            val full = if (lowered.startsWith("http")) trimmed else "https://$trimmed"
            val uri = Uri.parse(full)
            val host = uri.host?.lowercase() ?: ""
            val isSearch = SEARCH_HOSTS.any { host.contains(it) }
            var q: String? = null
            for (k in SEARCH_KEYS) {
                q = uri.getQueryParameter(k)
                if (!q.isNullOrBlank()) break
            }
            if (isSearch && !q.isNullOrBlank()) {
                json.put("type", "SEARCH").put("title", q.trim()).put("url", full)
            } else {
                val title = if (lastWinTitle.isNotBlank() &&
                    System.currentTimeMillis() - lastWinTitleAt < 90_000
                ) lastWinTitle else host.removePrefix("www.")
                json.put("type", "BROWSER").put("title", title.take(120)).put("url", full)
            }
        }

        EventStore.addEvent(applicationContext, json)
    }

    /** يقرأ نص شريط العنوان أو حقل البحث في ويدجت جوجل */
    private fun readAddressBar(pkg: String, root: AccessibilityNodeInfo): String? {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var scanned = 0
        var bestById: String? = null
        var bestGenericUrl: String? = null
        var bestGoogleEdit: String? = null

        val isGoogleWidget = pkg.contains("googlequicksearchbox")

        while (stack.isNotEmpty() && scanned < 400) {
            val node = stack.removeFirst()
            scanned++
            val text = node.text?.toString()?.trim()
            val viewId = node.viewIdResourceName?.lowercase() ?: ""

            if (!text.isNullOrBlank() && text.length <= 2000 && !isHintText(text)) {
                val looksAddress = ADDRESS_ID_HINTS.any { viewId.contains(it) && !viewId.contains("icon") && !viewId.contains("clear") }
                val looksUrl = Regex("^[\w-]+(\.[\w-]+)+.*").matches(text) || text.startsWith("http", true)
                val isEditText = node.className?.toString()?.contains("EditText") == true

                if (looksAddress) {
                    if (bestById == null || (isEditText && bestById != null)) bestById = text
                } else if (looksUrl && bestGenericUrl == null) {
                    bestGenericUrl = text
                } else if (isGoogleWidget && (isEditText || node.isEditable) && text.length in 2..120) {
                    bestGoogleEdit = text
                }
            }

            if (node.isEditable && !text.isNullOrBlank() && bestById == null && looksLikeAddressField(node)) {
                bestById = text
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { stack.add(it) }
            }
        }
        return bestById ?: bestGoogleEdit ?: bestGenericUrl
    }

    private fun looksLikeAddressField(node: AccessibilityNodeInfo): Boolean {
        val id = node.viewIdResourceName?.lowercase() ?: ""
        return id.isNotEmpty() && ADDRESS_ID_HINTS.any { id.contains(it) }
    }

    private fun windowHasIncognitoHint(pkg: String): Boolean {
        try {
            val root = rootInActiveWindow ?: return false
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.add(root)
            var n = 0
            while (stack.isNotEmpty() && n < 60) {
                val node = stack.removeFirst()
                n++
                val txt = node.text?.toString() ?: node.contentDescription?.toString() ?: ""
                if (INCOGNITO_HINTS.any { txt.contains(it, true) }) return true
                for (i in 0 until node.childCount) node.getChild(i)?.let { stack.add(it) }
            }
        } catch (_: Exception) {}
        return false
    }

    private fun browserName(pkg: String): String = when {
        pkg.contains("chrome") -> "Chrome"
        pkg == "com.sec.android.app.sbrowser" || pkg == "com.samsung.android.internet" -> "Samsung Internet"
        pkg.contains("firefox") || pkg.contains("focus") -> "Firefox"
        pkg.contains("emmx") -> "Edge"
        pkg.contains("opera") -> "Opera"
        pkg.contains("brave") -> "Brave"
        pkg.contains("UCMobile") || pkg.contains("uc.browser") -> "UC Browser"
        pkg.contains("duckduckgo") -> "DuckDuckGo"
        pkg.contains("googlequicksearchbox") || pkg.contains("searchlite") -> "بحث جوجل"
        pkg.contains("vivaldi") -> "Vivaldi"
        pkg.contains("kiwi") -> "Kiwi"
        pkg.contains("yandex") -> "Yandex"
        else -> pkg.substringAfterLast('.').ifBlank { "متصفح" }
    }
}
