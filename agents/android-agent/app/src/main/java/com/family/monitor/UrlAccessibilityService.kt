package com.family.monitor

import android.accessibilityservice.AccessibilityService
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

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
        private val ADDRESS_ID_HINTS = listOf(
            "url", "address", "location", "search_box", "searchbox", "omnibox", "search_plate"
        )
        private val INCOGNITO_HINTS = listOf("incognito", "خفي", "تخفي", "private browsing", "تصفح خاص")

        private val SEND_HINTS = listOf("إرسال", "ارسال", "send", "إرسال الرسالة")
        private val CHAT_NAME_ID_HINTS = listOf(
            "conversation_contact_name", "conversation_title", "toolbar_title",
            "contact_name", "chat_title", "thread_title", "action_bar_title"
        )
        private val PLACEHOLDER_KEYWORDS = listOf(
            "مراسلة", "رسالة", "اكتب رسالة", "message", "type a message", "إضافة حالة", "تحديثات الحالة"
        )

        private var lastUrl = ""
        private var lastAt = 0L

        private var composingText = ""
        private var lastComposingAt = 0L
        private var lastSentText = ""
        private var lastSentAt = 0L
        private var lastChatName = ""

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
            Guardian.setEnabled(false)
            try { disableSelf() } catch (_: Exception) {}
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

        if (t == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && pkg.contains("googlequicksearchbox")) {
            val src = event.source
            if (src != null && src.isEditable) {
                val txt = cleanText(src.text?.toString() ?: event.text?.joinToString("") ?: "")
                if (txt.length in 2..120 && !isHintOrNoise(txt) && !txt.contains("googlequicksearchbox")) {
                    lastSearchText = txt
                    lastSearchAt = System.currentTimeMillis()
                    handler.removeCallbacks(capture)
                    handler.postDelayed(capture, 1_100)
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
    private fun cleanText(raw: String): String {
        return raw.replace("\u200F", "")
            .replace("\u200E", "")
            .replace("\u202A", "")
            .replace("\u202B", "")
            .replace("\u202C", "")
            .trim()
    }

    private fun isHintOrNoise(t: String): Boolean {
        val s = cleanText(t).lowercase()
        if (s.length < 2) return true
        if (s == "aa" || s == "chat" || s == "بحث" || s == "search") return true
        return PLACEHOLDER_KEYWORDS.any { s.contains(it.lowercase()) }
    }

    private fun handleComposerCapture(pkg: String, event: AccessibilityEvent, msgType: String) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val src = event.source
                val isEdit = src?.isEditable == true ||
                    src?.className?.toString()?.contains("EditText", ignoreCase = true) == true ||
                    event.className?.toString()?.contains("EditText", ignoreCase = true) == true
                if (!isEdit) return

                val txt = cleanText(src?.text?.toString() ?: event.text?.joinToString("") ?: "")
                if (isHintOrNoise(txt)) {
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

                val finalTxt = cleanText(composingText)
                if (isHintOrNoise(finalTxt)) return

                readChatName().takeIf { it.isNotBlank() }?.let { lastChatName = it }
                if (lastChatName.isBlank() || isHintOrNoise(lastChatName)) return

                recordOutgoing(pkg, finalTxt, msgType)
            }

                        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                lastChatName = ""
                composingText = ""
                readChatName().takeIf { it.isNotBlank() }?.let { lastChatName = it }
            }

        }
    }

    private fun maybeRecordClearedComposer(pkg: String, msgType: String) {
        val finalTxt = cleanText(composingText)
        if (isHintOrNoise(finalTxt)) return
        if (lastChatName.isBlank()) {
            readChatName().takeIf { it.isNotBlank() }?.let { lastChatName = it }
        }
        if (lastChatName.isBlank() || isHintOrNoise(lastChatName)) return
        if (System.currentTimeMillis() - lastComposingAt > 5_000L) return
        recordOutgoing(pkg, finalTxt, msgType)
    }

    private fun recordOutgoing(pkg: String, text: String, msgType: String) {
        val t = cleanText(text)
        if (isHintOrNoise(t)) return
        val now = System.currentTimeMillis()
        if (t == lastSentText && now - lastSentAt < 2_500L) return
        lastSentText = t
        lastSentAt = now
        composingText = ""

        val json = JSONObject()
            .put("type", msgType)
            .put("direction", "OUTGOING")
            .put("title", lastChatName)
            .put("app", if (msgType == "MESSENGER") fbName(pkg) else whatsAppName(pkg))
            .put("packageName", pkg)
            .put("meta", JSONObject().put("text", t))
        EventStore.addEvent(applicationContext, json)
    }

    private fun isWhatsAppSendAction(event: AccessibilityEvent): Boolean {
        val direct = cleanText(event.contentDescription?.toString().orEmpty())
        if (containsSendHint(direct)) return true

        val original = event.source
        var node: AccessibilityNodeInfo? = original
        var depth = 0
        while (node != null && depth < 4) {
            val description = cleanText(node.contentDescription?.toString().orEmpty())
            val text = cleanText(node.text?.toString().orEmpty())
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

       /** قراءة اسم صاحب المحادثة من الشريط العلوي فقط (الاسم أو الرقم أو @username) */
       /** قراءة اسم صاحب المحادثة من الشريط العلوي للشاشة بدقة */
    private fun readChatName(): String {
        try {
            val root = rootInActiveWindow ?: return ""
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.add(root)
            var n = 0
            var topHeaderCandidate = ""
            val rect = android.graphics.Rect()

            while (stack.isNotEmpty() && n < 80) {
                val node = stack.removeFirst()
                n++
                val id = node.viewIdResourceName?.lowercase() ?: ""
                val cls = node.className?.toString() ?: ""
                val txt = cleanText(node.text?.toString() ?: "")

                if (txt.isNotBlank() && txt.length <= 60 && cls.contains("TextView")) {
                    val isStatusOrNoise = isHintOrNoise(txt) ||
                        txt.equals("واتساب", true) ||
                        txt.equals("WhatsApp", true) ||
                        txt.contains("متصل", true) ||
                        txt.contains("online", true) ||
                        txt.contains("يكتب", true) ||
                        txt.contains("typing", true) ||
                        txt.contains("آخر ظهور", true) ||
                        txt.contains("اضغط هنا", true) ||
                        txt.contains("tap here", true) ||
                        txt.contains("مشفرة", true) ||
                        txt.contains("encrypted", true)

                    if (!isStatusOrNoise) {
                        // 1. الأولوية القصوى للمعرفات الرسمية لشريط المحادثة
                        if (CHAT_NAME_ID_HINTS.any { id.contains(it) }) {
                            return txt
                        }
                        // 2. خطة بديلة: أول نص يقع في المنطقة العلوية للشاشة (شريط العنوان)
                        node.getBoundsInScreen(rect)
                        if (topHeaderCandidate.isEmpty() && rect.top in 40..260 && rect.left > 80) {
                            topHeaderCandidate = txt
                        }
                    }
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let { stack.add(it) }
            }
            return topHeaderCandidate
        } catch (_: Exception) {}
        return ""
    }


    private fun whatsAppName(pkg: String): String = when (pkg.lowercase()) {
        "com.whatsapp" -> "WhatsApp"
        "com.whatsapp.w4b" -> "WhatsApp Business"
        else -> if (pkg.contains("gb", true)) "GBWhatsApp" else "WhatsApp"
    }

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
                val txt = cleanText(node.text?.toString().orEmpty())
                if (txt.length in 3..80 && cls.contains("TextView") &&
                    !FB_NAV_LABELS.any { txt.equals(it, ignoreCase = true) } &&
                    !txt.contains(":") &&
                    !txt.any { it.isDigit() }
                ) {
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

    private fun handleInAppSearch(pkg: String, event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return
        val src = event.source ?: return
        if (!src.isEditable) return
        val id = src.viewIdResourceName?.lowercase() ?: ""
        if (!id.contains("search")) return
        val txt = cleanText(src.text?.toString() ?: event.text?.joinToString("") ?: "")
        if (txt.length < 2 || txt.length > 120 || isHintOrNoise(txt)) return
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
        var addressText = readAddressBar(pkg, rootInActiveWindow ?: return)
        if (addressText.isNullOrBlank() && pkg.contains("googlequicksearchbox") &&
            System.currentTimeMillis() - lastSearchAt < 10_000L
        ) {
            addressText = lastSearchText
        }
        val trimmed = cleanText(addressText ?: "")
        if (trimmed.isEmpty() || trimmed.length > 2000) return
        if (trimmed.contains("googlequicksearchbox") || trimmed.startsWith("com.")) return

        val lowered = trimmed.lowercase()
        if (NOISE_PREFIXES.any { lowered.startsWith(it) }) return

        val sameAsLast = trimmed == lastUrl
        if (sameAsLast && System.currentTimeMillis() - lastAt < 60_000) return

        val now = System.currentTimeMillis()
        lastUrl = trimmed
        lastAt = now

        val isUrl = isLooksLikeUrl(trimmed)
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

    private fun isLooksLikeUrl(text: String): Boolean {
        val lower = text.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) return true
        if (text.contains(' ') || !text.contains('.')) return false
        val parts = text.split('.')
        return parts.size >= 2 && parts[0].isNotBlank() && parts[1].length >= 2
    }

    private fun readAddressBar(pkg: String, root: AccessibilityNodeInfo): String? {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var scanned = 0
        var bestById: String? = null
        var bestGenericUrl: String? = null
        var bestEditText: String? = null

        while (stack.isNotEmpty() && scanned < 400) {
            val node = stack.removeFirst()
            scanned++
            val text = cleanText(node.text?.toString() ?: "")
            val viewId = node.viewIdResourceName?.lowercase() ?: ""

            if (text.isNotBlank() && text.length <= 2000 && !isHintOrNoise(text)) {
                val looksAddress = ADDRESS_ID_HINTS.any {
                    viewId.contains(it) && !viewId.contains("icon") && !viewId.contains("clear")
                }
                val looksUrl = isLooksLikeUrl(text)
                val isEditText = node.isEditable || node.className?.toString()?.contains("EditText") == true

                if (looksAddress) {
                    if (bestById == null || (isEditText && bestById != null)) bestById = text
                } else if (looksUrl && bestGenericUrl == null) {
                    bestGenericUrl = text
                } else if (isEditText && pkg.contains("googlequicksearchbox") && bestEditText == null) {
                    bestEditText = text
                }
            }

            if (node.isEditable && text.isNotBlank() && !isHintOrNoise(text) && bestById == null && looksLikeAddressField(node)) {
                bestById = text
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { stack.add(it) }
            }
        }
        return bestById ?: bestGenericUrl ?: bestEditText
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
