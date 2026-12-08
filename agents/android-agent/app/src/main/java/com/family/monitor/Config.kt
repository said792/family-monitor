package com.family.monitor

/**
 * إعدادات ثابتة محفورة داخل التطبيق.
 */
object Config {

    /** عنوان الخادم الرسمي — يظهر مسبقًا في شاشة الإعداد حتى لا يخطئ المستخدم */
    const val DEFAULT_SERVER_URL = "https://family-monitor.vercel.app"

    /**
     * الرمز السري من لوحة الاتصال لإظهار التطبيق بعد إخفاء الأيقونة.
     * يُكتب في تطبيق الهاتف هكذا:  *#*#7594#*#*  ثم زر الاتصال.
     */
    const val SECRET_CODE_HOST = "7594"

    /** المتصفحات المعروفة — تُستثنى من تبويب «التطبيقات» لأن نشاطها يُرصد في تبويب «بحث وتصفح» */
    private val BROWSER_PACKAGES = setOf(
        "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary",
        "com.chrome.beta", "com.android.chrome.debug",
        "com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta",
        "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.focus",
        "org.mozilla.fenix", "org.mozilla.fenix.debug",
        "com.opera.browser", "com.opera.browser.beta", "com.opera.mini.native",
        "com.opera.mini.native.beta", "com.opera.touch", "com.opera.gx",
        "com.microsoft.emmx", "com.microsoft.emmx.beta",
        "com.UCMobile.intl", "com.UCMobile", "com.uc.browser.en",
        "com.brave.browser", "com.brave.browser_beta",
        "com.vivaldi.browser", "com.duckduckgo.mobile.android", "org.torproject.torbrowser",
        "com.google.android.googlequicksearchbox", "com.google.android.apps.searchlite",
        "com.android.browser", "com.kiwibrowser.browser", "com.kiwibrowser.browser.mobile",
        "org.adblockplus.browser", "com.linkbubble.playstore", "com.ghostery.android.ghostery",
        "com.yandex.browser", "com.sec.android.app.webview", "com.samsung.android.internet"
    )

    /** هل هذه الحزمة متصفح؟ (تُستثنى من «فتح التطبيقات») */
    fun isBrowser(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p in BROWSER_PACKAGES || p.contains("chrome") ||
            p.endsWith("browser") || p.contains(".browser.")
    }

    /** هل هذه الحزمة من عائلة واتساب (الرسمي + بزنس + كل النسخ المعدلة)؟ */
    fun isWhatsApp(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.contains("whats") || p.contains("gbwhats") || p.endsWith("waplus")
    }

    /** عائلة فيسبوك: التطبيق الرئيسي + لايت + ماسنجر (لرصد الريلز والفيديوهات والروابط الداخلية) */
    fun isFacebook(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p == "com.facebook.katana" || p == "com.facebook.lite" ||
            p == "com.facebook.orca" || p == "com.facebook.mlite"
    }

    /** تطبيقات ماسنجر — إشعارات محادثاتها تُرصد مثل واتساب */
    fun isMessenger(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p == "com.facebook.orca" || p == "com.facebook.mlite" || p == "com.facebook.lite"
    }

    /**
     * تطبيقات البحث الداخلي (v2.7.2): حقل البحث فيها لا يمر عبر شريط عنوان،
     * فيُرصد مباشرة من حقل البحث نفسه (يوتيوب، تيك توك، انستجرام، فيسبوك،
     * ماسنجر، سناب شات، إكس، بينتريست). تُسلَّح فيها خدمة القراءة في الوضع
     * التلقائي لهذا الغرض — وقائمة الحماية المالية تبقى فوق الجميع.
     */
    private val SEARCHABLE_APP_PACKAGES = setOf(
        "com.google.android.youtube", "com.google.android.apps.youtube.music",
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
        "com.instagram.android", "com.facebook.katana", "com.facebook.lite",
        "com.facebook.orca", "com.facebook.mlite", "com.snapchat.android",
        "com.twitter.android", "com.pinterest"
    )

    /** هل هذا تطبيق بحث داخلي يُرصد حقل البحث فيه؟ (v2.7.2) */
    fun isSearchableApp(pkg: String): Boolean = pkg.lowercase() in SEARCHABLE_APP_PACKAGES

    // ---------- قائمة الحماية المالية ----------

    /**
     * التطبيقات المالية (بنوك/محافظ/دفع) لا تُرصد إطلاقًا: لا فتح تطبيق،
     * لا محتوى، لا أي حدث منها أو عنها — على كل مراحل المراقبة.
     * الحزم المثبتة أدناه متحقق منها من مصادر النشر الرسمية.
     */
    private val FINANCIAL_PACKAGES = setOf(
        "com.egyptianbanks.instapay",   // InstaPay مصر
        "com.etisalat.ewallet",          // e& money — محفظة اتصالات
        "com.fawry.myfawry"             // myFawry — فوري
    )

    /** كلمات تُميّز أي تطبيق مالي من اسم حزمته أو اسمه المعروض (عربي/إنجليزي) */
    private val FINANCIAL_KEYWORDS = listOf(
        "instapay", "fawry", "meeza", "telda", "valu", "halan", "khazna",
        "sympl", "moneyfellows", "cash", "wallet", "bank", "money",
        "finance", "paisa", "pay", "ewallet", "visa", "mastercard",
        "بنك", "محفظة", "فوري", "انستاباي", "فيزا", "دفع"
    )

    /** هل هذه حزمة/اسم تطبيق مالي؟ يُفحص على اسم الحزمة والاسم المعروض معًا */
    fun isFinancialApp(nameOrPkg: String): Boolean {
        val p = nameOrPkg.lowercase()
        if (p in FINANCIAL_PACKAGES) return true
        return FINANCIAL_KEYWORDS.any { p.contains(it) }
    }
}
