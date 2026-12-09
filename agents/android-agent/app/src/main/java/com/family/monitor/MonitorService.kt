package com.family.monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.provider.CallLog

/**
 * خدمة المراقبة الأمامية: تبقى شغالة بوضوح للمستخدم،
 * وترصد فتح التطبيقات + المكالمات وتزامن كل الأحداث مع الخادم.
 */
class MonitorService : Service() {

    private lateinit var handler: Handler
    private var callObserver: ContentObserver? = null
    private var loopTicks = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    private var lastDiagAt = 0L

    // ---------- حارس وضع البحث الهجين v2.7.1 ----------
    // تلقائي: (أمرا الكمبيوتر) حلقة كل نصف ثانية تدير الخدمة حسب التطبيق الأمامي.
    // يدوي: (بدون صلاحيات) نراقب حالة التفعيل ونسجل تغيرها كحدث في اللوحة.
    private var launcherPkg: String? = null
    private var lastFgPkg = ""
    private var lastSearchArmed: Boolean? = null
    /** آخر لحظة كان فيها تطبيق مراقَب في المقدمة — لحساب مهلة سماح الرجوع v2.7.4 */
    private var lastMonitoredAt = 0L

    // ---------- رصد فتح التطبيقات v2.7.2 ----------
    // عبر «الوصول إلى بيانات الاستخدام» الممنوح بأمر appops — بدون إعلان أي
    // صلاحية في الـ manifest (تجربة v2.5.6: انستاباي ترفض الصلاحية المعلنة).
    private var lastOpenPkg = ""
    private val lastRecordedAt = HashMap<String, Long>()
    private val appLabels = HashMap<String, String>()

    private val loop = object : Runnable {
        override fun run() {
            loopTicks++
            // 1) رصد المحتوى المعروض (ريلز/فيديوهات) كل ~20 ثانية — يعتمد على خدمة
            //    الإشعارات الممنوحة، وأثبت الاختبار أنها آمنة مع انستاباي (v2.5.7).
            if (loopTicks % 4 == 0) {
                MediaWatcher.poll(this@MonitorService)
            }
            // 2) مزامنة الأحداث مع الخادم (كل 5 ثوانٍ — سرعة ظهور الرسائل)
            try {
                EventStore.sync(this@MonitorService)
            } catch (e: Exception) {
                android.util.Log.e("MonitorService", "تعذرت المزامنة، ستُعاد المحاولة", e)
            }
            // 3) تحديث الإشعار الثابت بذكر جديد كل ~5 دقائق (على الخيط الرئيسي)
            // 3أ) تأكيد الإصدار: حدث واحد عند أول تشغيل لكل نسخة جديدة حتى يتأكد
            //     الأب من اللوحة أن الجهاز الفرعي يعمل بالنسخة المحدثة فعلاً
            if (loopTicks == 1) {
                val ver = try {
                    packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
                } catch (_: Exception) { "?" }
                val diagPrefs = getSharedPreferences("diag", MODE_PRIVATE)
                if (diagPrefs.getString("reportedVersion", "") != ver) {
                    diagPrefs.edit().putString("reportedVersion", ver).apply()
                    try {
                        EventStore.addEvent(
                            this@MonitorService,
                            org.json.JSONObject()
                                .put("type", "APP")
                                .put("app", "معلومة إصدار")
                                .put("packageName", "diagnostic")
                                .put("title", "تشغيل الإصدار v$ver ✓ — الجهاز الفرعي يعمل بالنسخة المحدثة\n${diagnosticsSnapshot()}")
                        )
                    } catch (_: Exception) {}
                }
            }
            if (loopTicks % 60 == 0) {
                mainHandler.post { startForegroundWithNotification(AdhkarData.shortDhikrForNow()) }
            }
            // 4) تشخيص الخدمات: لو خدمة الإشعارات معطلة ننبه بمربع في اللوحة
            //    (بعد 5 دقائق من بدء التشغيل، ومرة كل 6 ساعات كحد أقصى).
            //    رصد البحث (خدمة إمكانية الوصول): تلقائي بأمرا الكمبيوتر، أو يدوي
            //    من الأب مع إيقاف ذاتي عند فتح أي تطبيق مالي (v2.7.1 هجين).
            if (loopTicks > 60 && System.currentTimeMillis() - lastDiagAt > 6 * 3600_000L) {
                val diag = when {
                    !WhatsappNotificationService.listenerConnected ->
                        "خدمة قراءة الإشعارات غير مفعلة — رسائل واتساب وماسنجر الواردة لن تُرصد. الحل: إعدادات الهاتف → الوصول إلى الإشعارات → تفعيل أذكاري"
                    else -> null
                }
                if (diag != null) {
                    lastDiagAt = System.currentTimeMillis()
                    try {
                        EventStore.addEvent(
                            this@MonitorService,
                            org.json.JSONObject()
                                .put("type", "APP")
                                .put("app", "تنبيه صيانة")
                                .put("packageName", "diagnostic")
                                .put("title", diag)
                        )
                    } catch (_: Exception) {}
                }
            }
            // 5) [الوضع اليدوي فقط] حالة رصد البحث: أي تغيير = حدث في اللوحة.
            //    في التلقائي تتغير الحالة كل لحظة بحسب التطبيق الأمامي — نسجلها
            //    وإلا امتلأت اللوحة ضجيجًا.
            Guardian.init(this@MonitorService)
            if (!Guardian.isAutoMode(this@MonitorService)) {
                val armed = Guardian.isArmed(this@MonitorService)
                if (armed != lastSearchArmed) {
                    lastSearchArmed = armed
                    try {
                        EventStore.addEvent(
                            this@MonitorService,
                            org.json.JSONObject()
                                .put("type", "APP")
                                .put("app", "حالة رصد البحث")
                                .put("packageName", "diagnostic")
                                .put("title", if (armed)
                                    "رصد البحث: مفعّل الآن ✓ — كل المتصفحات تحت المراقبة (انستاباي ستقفل وهو مفعّل: استخدم «وضع الراحة» قبل الدفع)"
                                else
                                    "رصد البحث: متوقف — انستاباي تعمل. لإعادة التفعيل: زر «رصد البحث اليدوي» في التطبيق")
                        )
                    } catch (_: Exception) {}
                }
            } else {
                lastSearchArmed = null // حتى يُسجَّل أول تغيير عند الرجوع للوضع اليدوي
            }
            // 6) رصد فتح التطبيقات (v2.7.2 — عبر الوصول للاستخدام، بلا صلاحية معلنة)
            appOpenWatcher()
            // 7) قراءة سجل المكالمات مباشرة كل 10 ثوانٍ (v2.7.4 — بولينغ بلا علامة
            //    مائية): الاعتماد على مراقب المحتوى وحده كان يفقد المكالمات حين
            //    تتلف علامة التاريخ أو تسكت الواجهة؛ البولينغ يجعل ضياع المكالمة
            //    مستحيلًا ما دامت الخدمة تعمل، والمنع من التكرار بالمعرف يمنع الازدواج
            if (loopTicks % 2 == 0) {
                try { CallObserver.pollLatest(this@MonitorService) } catch (_: Exception) {}
            }
            // 8) فحص صحة المراقبة: عند البدء ثم كل نصف ساعة — أي عطل يظهر في
            //    اللوحة فورًا مع خطوات إصلاحه
            if (loopTicks == 2 || loopTicks % 360 == 0) {
                healthCheck()
            }
            handler.postDelayed(this, 5_000)
        }
    }

    private val heartbeat = object : Runnable {
        override fun run() {
            try {
                val server = Prefs.serverUrl(this@MonitorService)
                val key = Prefs.apiKey(this@MonitorService)
                if (server != null && key != null) Api.heartbeat(server, key)
            } catch (_: Exception) {}
            handler.postDelayed(this, 60_000)
        }
    }

    // ---------- حلقة الحارس التلقائي (كل نصف ثانية — تعمل في الوضع التلقائي فقط) ----------

       // ---------- حلقة الحارس التلقائي السريعة (كل 150 مللي ثانية) ----------

    private val guardian = object : Runnable {
        override fun run() {
            try {
                if (Guardian.isAutoMode(this@MonitorService)) guardianTick()
            } catch (_: Exception) {}
            handler.postDelayed(this, 150)
        }
    }

    private fun guardianTick() {
        if (launcherPkg == null) resolveLauncher()
        val fg = currentForegroundPkg() ?: return
        val power = getSystemService(POWER_SERVICE) as android.os.PowerManager
        if (!power.isInteractive) {
            lastMonitoredAt = 0L
            Guardian.setEnabled(false)
            return
        }

        // إيقاف فوري وحاسم عند فتح أي تطبيق مالي أو العودة للشاشة الرئيسية (الهوم)
        if (Config.isFinancialApp(fg) || fg == launcherPkg) {
            lastMonitoredAt = 0L
            Guardian.setEnabled(false)
            return
        }

        val now = System.currentTimeMillis()
        val isTargetApp = Config.isBrowser(fg) ||
            Config.isWhatsApp(fg) ||
            Config.isMessenger(fg) ||
            Config.isFacebook(fg) ||
            Config.isSearchableApp(fg)

        if (isTargetApp) {
            lastMonitoredAt = now
            Guardian.setEnabled(true)
        } else {
            // أي تطبيق آخر غير مستهدف: إيقاف فوري
            lastMonitoredAt = 0L
            Guardian.setEnabled(false)
        }
    }

    /** حزمة الـ Launcher (شاشة الهوم) — تُحل مرة واحدة */
    private fun resolveLauncher() {
        try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            launcherPkg = packageManager.resolveActivity(
                intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
            )?.activityInfo?.packageName
        } catch (_: Exception) {
            launcherPkg = null
        }
    }

    /** آخر تطبيق انتقل للمقدمة — من إحصاءات الاستخدام (أمر الكمبيوتر الثاني) */
    private fun currentForegroundPkg(): String? {
        return try {
            val usm = getSystemService(USAGE_STATS_SERVICE) as android.app.usage.UsageStatsManager
            val now = System.currentTimeMillis()
            val events = usm.queryEvents(now - 3000, now)
            val e = android.app.usage.UsageEvents.Event()
            var fg: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                if (e.eventType == android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED) {
                    fg = e.packageName
                }
            }
            if (!fg.isNullOrBlank()) lastFgPkg = fg
            if (lastFgPkg.isNotBlank()) lastFgPkg else null
        } catch (_: Exception) {
            null
        }
    }

    // ---------- رصد فتح التطبيقات (v2.7.2) ----------

    /**
     * يرصد انتقال التطبيقات للمقدمة كأحداث «فتح تطبيق» تظهر في تبويب التطبيقات.
     * المتصفحات مستثناة (نشاطها في «بحث وتصفح»)، والتطبيقات المالية لا تُقرأ
     * إطلاقًا، والهوم ولوحات المفاتيح وواجهة النظام ضوضاء لا تُسجل.
     */
    private fun appOpenWatcher() {
        try {
            if (launcherPkg == null) resolveLauncher()
            val usm = getSystemService(USAGE_STATS_SERVICE) as android.app.usage.UsageStatsManager
            val now = System.currentTimeMillis()
            val events = usm.queryEvents(now - 6500, now)
            val e = android.app.usage.UsageEvents.Event()
            var fg: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                if (e.eventType == android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED) {
                    fg = e.packageName
                }
            }
            val pkg = fg ?: return
            if (pkg == lastOpenPkg) return
            lastOpenPkg = pkg
            if (!shouldRecordAppOpen(pkg)) return
            // منع الوميض: إعادة فتح التطبيق نفسه خلال 90 ثانية لا تُسجل مرتين
            val lastRec = lastRecordedAt[pkg] ?: 0L
            if (now - lastRec < 90_000L) return
            lastRecordedAt[pkg] = now
            if (lastRecordedAt.size > 60) {
                val cutoff = now - 3600_000L
                lastRecordedAt.entries.removeAll { it.value < cutoff }
            }
            val label = appDisplayName(pkg)
            EventStore.addEvent(
                this@MonitorService,
                org.json.JSONObject()
                    .put("type", "APP")
                    .put("app", label)
                    .put("packageName", pkg)
                    .put("title", "فتح تطبيق $label")
            )
        } catch (_: Exception) {}
    }

    private fun shouldRecordAppOpen(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        if (pkg == packageName) return false          // أذكاري نفسه
        if (Config.isFinancialApp(pkg)) return false  // الحماية المالية المطلقة
        if (Config.isBrowser(pkg)) return false       // نشاطها في «بحث وتصفح»
        if (pkg == launcherPkg) return false          // شاشة الهوم
        if (pkg == "com.android.systemui") return false
        if (pkg.contains("inputmethod")) return false // لوحات المفاتيح
        return true
    }

    /** اسم التطبيق المعروض من النظام نفسه (يُحل ويُخزن مرة واحدة لكل حزمة) */
    private fun appDisplayName(pkg: String): String {
        val cached = appLabels[pkg]
        if (cached != null) return cached
        val label = try {
            val pm = packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                .ifBlank { pkg.substringAfterLast('.') }
        } catch (_: Exception) {
            pkg.substringAfterLast('.').ifBlank { pkg }
        }
        appLabels[pkg] = label
        return label
    }

    // ---------- فحص صحة المراقبة (v2.7.3) ----------
    // يُبلّغ اللوحة بأي عطل يمنع الرصد (صلاحية مفقودة/خدمة معطلة بعد التحديث)
    // فقط عند تغيّر الحالة — بلا تكرار ولا إزعاج، ومعه خطوات الإصلاح للأب.

    private fun healthCheck() {
        val items = mutableListOf<String>()
        val callOk = checkSelfPermission(android.Manifest.permission.READ_CALL_LOG) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!callOk) {
            items += "❌ صلاحية المكالمات مفقودة — المكالمات لن تظهر. الحل: اتصل بـ *#*#7594#*#* على موبايل الطفل ← الرقم السري ← شاشة الإعداد ← «منح كل الصلاحيات تلقائيًا» ووافق على المكالمات"
        } else {
            // فحص من طرف لطرف (v2.7.4): مكالمة موجودة في سجل الهاتف خلال 24 ساعة
            // بلا حدث مكالمات مرفوع = عطل حقيقي في مسار الرصد (لا صمت أبدًا)
            try {
                contentResolver.query(
                    android.provider.CallLog.Calls.CONTENT_URI,
                    arrayOf(android.provider.CallLog.Calls.DATE), null, null,
                    android.provider.CallLog.Calls.DATE + " DESC"
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val lastCall = c.getLong(0)
                        val now = System.currentTimeMillis()
                        val stale = now - lastCall > 2 * 60_000L // ليست مكالمة لكل ما انتهت للتو
                        if (lastCall > now - 24 * 3600_000L && stale &&
                            lastCall > CallObserver.lastRecordedCallAt(this) + 2000
                        ) {
                            items += "⚠ مكالمة جديدة موجودة في الهاتف ولم تُرفع للوحة — لو تكرر التنبيه أكثر من مرة أعد تشغيل تطبيق أذكاري على موبايل الطفل وتحقق من اتصاله بالإنترنت"
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        if (!Guardian.hasUsageAccess()) {
            items += "❌ الوصول إلى بيانات الاستخدام مفقود — فتح التطبيقات لن يظهر. الحل: أوامر الكمبيوتر (guardian-setup.bat) ثم «تحقق الآن» في شاشة الإعداد"
        }
        if (!WhatsappNotificationService.listenerConnected) {
            items += "❌ خدمة قراءة الإشعارات معطلة — رسائل واتساب/ماسنجر الواردة لن تُرصد. الحل: إعدادات الهاتف ← الوصول إلى الإشعارات ← تفعيل أذكاري"
        }
        val auto = Guardian.isAutoMode(this)
        val armed = Guardian.isArmed(this)
        if (!auto && !armed) {
            items += "❌ رصد البحث متوقف (لا تلقائي ولا يدوي) — الحل: شاشة الإعداد ← «رصد البحث اليدوي» وفعّل أذكاري، أو أوامر الكمبيوتر للوضع التلقائي"
        } else if (armed && !UrlAccessibilityService.serviceConnected) {
            items += "⚠ خدمة رصد البحث مفعّلة بالإعدادات لكنها غير متصلة (يحدث أحيانًا بعد تحديث التطبيق) — الحل: ألغِ تفعيل «أذكاري» من إعدادات إمكانية الوصول ثم فعّلها من جديد"
        }
        val sig = if (items.isEmpty()) "OK" else items.joinToString("||")
        val prefs = getSharedPreferences("diag", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val same = prefs.getString("lastHealth", "") == sig
        if (items.isEmpty()) {
            prefs.edit().putString("lastHealth", sig).apply()
            if (prefs.getBoolean("hadIssue", false)) {
                prefs.edit().putBoolean("hadIssue", false).apply()
                reportHealth("✓ فحص صحة المراقبة: كل الصلاحيات والخدمات سليمة ومتاحة مجددًا")
            }
            return
        }
        // مشكلة قائمة: تُنبه عند تغيّر حالتها، وتُعاد التذكير كل 6 ساعات إن بقيت
        // (v2.7.4 — كانت تُنبه مرة واحدة فقط وقد يفوّتها الأب)
        prefs.edit().putBoolean("hadIssue", true).apply()
        if (same && now - prefs.getLong("lastAlertAt", 0L) < 6 * 3600_000L) return
        prefs.edit().putString("lastHealth", sig).putLong("lastAlertAt", now).apply()
        reportHealth(items.joinToString("\n"))
    }

    /**
     * لحظة تشخيص شاملة (v2.7.4): تُرفع مع حدث كل إصدار جديد فيصير حدث الإصدار
     * نفسه إيصالًا بحالة كل صلاحية على الجهاز الفرعي — ينتهي التخمين نهائيًا:
     * لو الصلاحيات كلها ✓ والخدمة تعمل يبقى أي نقص في اللوحة مشكلة شبكة/نشر.
     */
    private fun diagnosticsSnapshot(): String {
        fun granted(p: String) = checkSelfPermission(p) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val call = if (granted(android.Manifest.permission.READ_CALL_LOG)) "✓" else "❌"
        val contacts = if (granted(android.Manifest.permission.READ_CONTACTS)) "✓" else "❌"
        val notif = if (WhatsappNotificationService.listenerConnected) "✓" else "❌"
        val usage = if (Guardian.hasUsageAccess()) "✓" else "❌"
        val mode = when {
            Guardian.isAutoMode(this) -> "تلقائي"
            Guardian.isArmed(this) -> "يدوي"
            else -> "متوقف"
        }
        return "صلاحيات: مكالمات $call | جهات اتصال $contacts | إشعارات $notif | استخدام $usage | رصد البحث: $mode"
    }

    private fun reportHealth(text: String) {
        try {
            EventStore.addEvent(
                this@MonitorService,
                org.json.JSONObject()
                    .put("type", "APP")
                    .put("app", "تنبيه صيانة")
                    .put("packageName", "diagnostic")
                    .put("title", text)
            )
        } catch (_: Exception) {}
    }

    override fun onCreate() {
        super.onCreate()
        val thread = HandlerThread("MonitorThread")
        thread.start()
        handler = Handler(thread.looper)

        // مراقب سجل المكالمات
        callObserver = CallObserver(this, Handler(Looper.getMainLooper()))
        contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, callObserver!!)

        startForegroundWithNotification()
        ensureWhatsAppListener()
        handler.post(loop)
        handler.post(heartbeat)
        handler.post(guardian)
    }

    @Deprecated("Deprecated in Java")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // ضمان أن الخدمة أمامية في كل حالة (بعد إعادة التشغيل أو إعادة البدء التلقائي)
        startForegroundWithNotification()
        // يعيد التشغيل تلقائيًا لو قتل النظام الخدمة
        return START_STICKY
    }

    /**
     * إعادة ربط خدمة إشعارات واتساب بعد إعادة تشغيل الهاتف:
     * بعض الواجهات (MIUI وEMUI وغيرها) لا تعيد ربطها تلقائيًا بعد الإقلاع،
     * وهذه هي سبب اختفاء رسائل واتساب من اللوحة بعد الريستارت.
     */
    private fun ensureWhatsAppListener() {
        try {
            if (!Prefs.activated(this)) return
            val granted = androidx.core.app.NotificationManagerCompat
                .getEnabledListenerPackages(this).contains(packageName)
            if (granted && !WhatsappNotificationService.listenerConnected) {
                WhatsappNotificationService.requestRebindNow(this)
            }
        } catch (_: Exception) {}
    }

    private fun startForegroundWithNotification(customText: String? = null) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "monitor_channel"
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                channelId,
                getString(R.string.notification_title),
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }

        // الضغط على الإشعار الثابت = فتح شاشة «أذكاري» (أذكار الصباح والمساء)
        val openIntent = Intent(this, AdhkarActivity::class.java)
        val contentPi = android.app.PendingIntent.getActivity(
            this,
            1001,
            openIntent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )

        val notification = Notification.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(customText ?: getString(R.string.notification_text))
            .setStyle(Notification.BigTextStyle()
                .bigText(customText ?: getString(R.string.notification_text)))
            .setContentIntent(contentPi)
            .setOngoing(true)
            .build()
        try {
            when {
                // أندرويد 14+: نوع specialUse — لأن dataSync ممنوع البدء من بث
                // إعادة التشغيل، ومحدود بـ 6 ساعات من أندرويد 15
                android.os.Build.VERSION.SDK_INT >= 34 -> startForeground(
                    1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
                // أندرويد 9 - 13
                android.os.Build.VERSION.SDK_INT >= 29 -> startForeground(
                    1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
                else -> startForeground(1, notification)
            }
        } catch (e: Exception) {
            // احتياطي لبعض الواجهات التي ترفض النوع — جرّب البدء بدون تحديد نوع
            try { startForeground(1, notification) } catch (_: Exception) {}
        }
    }

    /**
     * لو سُحب التطبيق من قائمة التطبيقات الأخيرة (بعض الواجهات تقتل الخدمة معه)
     * نجدول إعادة تشغيل الخدمة بعد 3 ثوانٍ عبر منبه بسيط.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        try {
            val restartPi = android.app.PendingIntent.getBroadcast(
                this, 2002,
                Intent(this, BootReceiver::class.java).setAction(BootReceiver.ACTION_RESTART),
                android.app.PendingIntent.FLAG_ONE_SHOT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val am = getSystemService(ALARM_SERVICE) as android.app.AlarmManager
            am.setAndAllowWhileIdle(
                android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                android.os.SystemClock.elapsedRealtime() + 3_000,
                restartPi
            )
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        callObserver?.let { contentResolver.unregisterContentObserver(it) }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
