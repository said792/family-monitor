package com.family.monitor

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * شاشة إعداد الجهاز الفرعي.
 * زر واحد يجلب كل الصلاحيات بالترتيب تلقائيًا، وبعد التسجيل تُخفى الأيقونة تلقائيًا
 * (والرجوع بكود الاتصال *#*#7594#*#* أو ضغط طويل على عنوان «أذكاري» — v2.7.3).
 */
class SetupActivity : AppCompatActivity() {

    private lateinit var etServer: EditText
    private lateinit var etCode: EditText
    private lateinit var etName: EditText
    private lateinit var statusView: TextView

    // خطوة معالج الصلاحيات الجارية: 0=الوصول، 1=الاستخدام، 2=الإشعارات (-1 = متوقف)
    private var wizardIndex = -1

    // خطوة مؤجلة: اعرض رسالة النجاح بعد الرجوع من حوار استثناء البطارية
    private var pendingSuccessDialog = false

    // خطوة مؤجلة: افتح إعدادات التشغيل التلقائي بعد الرجوع من حوار استثناء البطارية
    private var pendingAutostart = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }

        layout.addView(TextView(this).apply {
            text = "إعداد الجهاز الفرعي"
            textSize = 20f
            setPadding(0, pad, 0, pad / 2)
        })

        etServer = EditText(this).apply {
            hint = "عنوان الخادم (مثل: https://xxxx.vercel.app)"
            setText(Prefs.serverUrl(this@SetupActivity) ?: Config.DEFAULT_SERVER_URL)
        }
        etCode = EditText(this).apply {
            hint = "كود الاقتران (من إعدادات اللوحة)"
        }
        etName = EditText(this).apply {
            hint = "اسم الجهاز في اللوحة"
            setText(Prefs.deviceName(this@SetupActivity) ?: Build.MODEL ?: "هاتف أندرويد")
        }
        layout.addView(etServer)
        layout.addView(etCode)
        layout.addView(etName)

        // ===== زر واحد لكل الصلاحيات — معالج تلقائي خطوة بخطوة =====
        layout.addView(Button(this).apply {
            text = "منح كل الصلاحيات تلقائيًا (واحدة تلو الأخرى)"
            setOnClickListener { startPermissionWizard() }
        })

        // ===== خطوة التشغيل بعد إعادة تشغيل الهاتف (حتى تستمر المراقبة بعد الريستارت) =====
        layout.addView(Button(this).apply {
            text = "السماح بالتشغيل بعد إعادة تشغيل الهاتف (مهم)"
            setOnClickListener { requestBootReliability() }
        })

        // ===== حارس وضع البحث الهجين v2.7.1: زران — تلقائي (أوامر الكمبيوتر) ويدوي =====
        layout.addView(Button(this).apply {
            text = "تشغيل الحارس التلقائي (أوامر الكمبيوتر — مرة واحدة) 🛡"
            setOnClickListener { showGuardianDialog() }
        })

        layout.addView(Button(this).apply {
            text = "رصد البحث اليدوي: تشغيل / وضع الراحة (بدون كمبيوتر)"
            setOnClickListener { toggleSearchMode() }
        })

        layout.addView(Button(this).apply {
            text = "تسجيل الجهاز وبدء المراقبة (وإخفاء الأيقونة)"
            setOnClickListener { onRegisterClicked() }
        })

        statusView = TextView(this).apply {
            textSize = 14f
            setPadding(0, pad, 0, 0)
        }
        layout.addView(statusView)

            layout.addView(TextView(this).apply {
                text = "بعد التسجيل تُخفى الأيقونة تلقائيًا والمراقبة تستمر.\n" +
                    "وبعد التسجيل سيطلب التطبيق «السماح بالعمل في الخلفية»\n" +
                    "حتى تبدأ المراقبة تلقائيًا بعد أي إعادة تشغيل للهاتف.\n\n" +
                    "للرجوع في أي وقت (v2.7.3 — بلا أي أيقونة ظاهرة للطفل):\n" +
                    "• اتصل من موبايل الطفل:  *#*#7594#*#*  ثم زر الاتصال، أو\n" +
                    "• من شاشة الأذكار: اضغط ضغطًا طويلًا على عنوان «أذكاري»،\n" +
                    "ثم أدخل الرقم السري (كود الاقتران) — ستظهر الأيقونة فورًا."
            textSize = 13f
            setPadding(0, pad * 2, 0, 0)
        })

        setContentView(ScrollView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(layout)
        })
        refreshStatus()

        // الصلاحيات العادية تُطلب بمربع حوار النظام مباشرة (بدون شاشات إعدادات)
        ActivityCompat.requestPermissions(
            this,
            arrayOf(
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.POST_NOTIFICATIONS
            ),
            100
        )
    }

    // ---------- فحص كل صلاحية ----------

    private fun hasCallLog(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    private fun hasNotificationListener(): Boolean =
        androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    /** هل التطبيق مستثنى من تحسينات البطارية (يسمح بالعمل المستمر وإعادة التشغيل التلقائي)؟ */
    private fun isIgnoringBatteryOpt(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    /** هل «الوصول إلى بيانات الاستخدام» ممنوح؟ (أمر الكمبيوتر الثاني) */
    private fun hasUsageAccess(): Boolean = Guardian.hasUsageAccess()

    /** خطوات سلاح الحارس التلقائي: الأمران يُنفَّذان مرة واحدة من الكمبيوتر */
    private fun showGuardianDialog() {
        val msg = "بعد إزالة رقابة Family Link من موبايل محمد وإعادة تشغيله:\n\n" +
            "1) على موبايل الطفل: الإعدادات ← حول الهاتف ← اضغط «رقم الإصدار» 7 مرات حتى تظهر «خيارات المطور»\n" +
            "2) خيارات المطور ← فعّل «تصحيح USB»\n" +
            "3) وصّل الموبايل بالكمبيوتر بكابل بيانات واضغط «السماح» على الموبايل\n" +
            "4) على الكمبيوتر: حمّل أدوات جوجل (platform-tools) وفك ضغطها،\n" +
            "   ثم ضع ملف guardian-setup.bat داخل المجلد وشغّله بنقرة مزدوجة —\n" +
            "   الأمران جاهزان بداخله تلقائيًا\n\n" +
            "5) ارجع هنا واضغط «تحقق الآن»\n\n" +
            "النتيجة: الوضع التلقائي — رصد البحث يعمل وحده في كل المتصفحات،\n" +
            "وانستاباي تفتح عاديًا في كل الأوقات، بلا أي تدخل يدوي.\n\n" +
            "ملاحظة: لو الأوامر رجعت SecurityException فالرقابة لسه شغالة —\n" +
            "أكمل إزالة Family Link أولًا. والمسار اليدوي (الزر التاني) شغّال دايمًا."
        android.app.AlertDialog.Builder(this)
            .setTitle("تشغيل الحارس التلقائي 🛡")
            .setMessage(msg)
            .setPositiveButton("تحقق الآن") { _, _ ->
                Guardian.init(this)
                when {
                    Guardian.isAutoMode(this) ->
                        Toast.makeText(this, "الوضع التلقائي جاهز ✓ — سيبدأ خلال ثوانٍ", Toast.LENGTH_LONG).show()
                    !Guardian.canWrite() ->
                        Toast.makeText(this, "لسه ناقص الأمر الأول — أكمل إزالة Family Link ثم أعد التنفيذ", Toast.LENGTH_LONG).show()
                    else ->
                        Toast.makeText(this, "لسه ناقص الأمر الثاني — أعد تشغيل الملف ثم «تحقق الآن»", Toast.LENGTH_LONG).show()
                }
                refreshStatus()
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    /**
     * v2.7.0: تشغيل/إيقاف رصد البحث — بدون أي صلاحيات.
     * يفتح شاشة إمكانية الوصول مباشرة: الأب يفعّل «أذكاري» لبدء الرصد،
     * أو يلغيه لوضع الراحة (انستاباي تعمل). التوقف التلقائي عند فتح أي تطبيق
     * مالي يحدث من داخل الخدمة نفسها (disableSelf) دون تدخل.
     */
    private fun toggleSearchMode() {
        Guardian.init(this)
        if (Guardian.isAutoMode(this)) {
            Toast.makeText(
                this,
                "الوضع التلقائي شغّال — يدير رصد البحث وانستاباي لوحده، مش محتاج الزر ده",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val armed = Guardian.isArmed(this)
        if (armed) {
            Toast.makeText(
                this,
                "رصد البحث شغّال الآن. لاستخدام انستاباي: ألغِ تفعيل «أذكاري» من الشاشة التالية (وضع الراحة)، ثم أعِد تفعيله بعد الخصم",
                Toast.LENGTH_LONG
            ).show()
        } else {
            Toast.makeText(
                this,
                "فعّل «أذكاري» من الشاشة التالية — سيبدأ رصد البحث في كل المتصفحات فورًا (انستاباي ستتوقف مؤقتًا حتى وضع الراحة)",
                Toast.LENGTH_LONG
            ).show()
        }
        try {
            startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Exception) {}
    }

    private fun refreshStatus() {
        Guardian.init(this)
        val registered = Prefs.apiKey(this) != null
        val notifications = hasNotificationListener()
        val auto = Guardian.isAutoMode(this)
        val searchArmed = Guardian.isArmed(this)
        val callLog = hasCallLog()
        val hidden = Prefs.hideIcon(this)
        statusView.text = buildString {
            appendLine("حالة التسجيل: ${if (registered) "مسجل ✓" else "غير مسجل ✗"}")
            appendLine("واتساب (الإشعارات): ${if (notifications) "✓" else "✗"} · المكالمات: ${if (callLog) "✓" else "✗"}")
            appendLine(
                when {
                    auto -> "رصد البحث (كل المتصفحات): تلقائي ✓ — يعمل ويحمي انستاباي لوحده"
                    searchArmed -> "رصد البحث (كل المتصفحات): يدوي مفعّل ✓ — قبل انستاباي اضغط «وضع الراحة»"
                    else -> "رصد البحث (كل المتصفحات): متوقف — للتلقائي: الأمران من الزر الأول، أو شغّله يدويًا من الزر الثاني"
                }
            )
            appendLine("التشغيل بعد إعادة التشغيل: ${if (isIgnoringBatteryOpt()) "جاهز ✓" else "يحتاج سماح ✗ — اضغط الزر أعلاه"}")
            appendLine("أيقونة التطبيق: ${if (hidden) "مخفية — الرجوع من إشعار «أذكاري» ثم زر الترس ⚙" else "ظاهرة ✓"}")
            append("أحداث في انتظار الإرسال: ${EventStore.pendingCount(this@SetupActivity)}")
        }
    }

    // ---------- معالج الصلاحيات التلقائي ----------

    private fun wizardChecks(): List<() -> Boolean> = listOf(
        { hasNotificationListener() }
    )

    private fun startPermissionWizard() {
        // الصلاحيات العادية أولًا (حوار مباشر من النظام)
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.POST_NOTIFICATIONS),
            100
        )
        wizardIndex = -1
        openNextMissing(0)
    }

    private fun openNextMissing(from: Int) {
        val checks = wizardChecks()
        val hints = listOf(
            "١/١ — فعّل «أذكاري» من قائمة الوصول إلى الإشعارات ثم ارجع"
        )
        val intents = listOf(
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        )

        for (i in from until checks.size) {
            if (!checks[i]()) {
                wizardIndex = i
                Toast.makeText(this, hints[i], Toast.LENGTH_LONG).show()
                startActivity(intents[i])
                return
            }
        }
        wizardIndex = -1
        Toast.makeText(this, "كل الصلاحيات ممنوحة ✓", Toast.LENGTH_LONG).show()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        // بعد الرجوع من حوار استثناء البطارية بعد التسجيل: اعرض رسالة النجاح
        if (pendingSuccessDialog) {
            pendingSuccessDialog = false
            showSuccessAndHide()
            return
        }
        // بعد الرجوع من حوار استثناء البطارية (زر يدوي): افتح إعدادات الشركة
        if (pendingAutostart) {
            pendingAutostart = false
            openAutostartSettings()
            return
        }
        // عند العودة من شاشة الإعدادات نكمل الخطوة التالية تلقائيًا
        if (wizardIndex >= 0) {
            val checks = wizardChecks()
            val i = wizardIndex
            wizardIndex = -1
            if (checks[i]()) {
                openNextMissing(i + 1)
            } else {
                Toast.makeText(this, "الصلاحية لم تُمنح — اضغط زر الصلاحيات مرة أخرى للمتابعة", Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---------- التشغيل بعد إعادة تشغيل الهاتف ----------

    /**
     * خطوة واحدة تضمن استمرار المراقبة بعد إعادة تشغيل الهاتف:
     * 1) استثناء التطبيق من تحسينات البطارية (حوار نظام رسمي).
     * 2) فتح صفحة «التشغيل التلقائي» الخاصة بشركة الهاتف (شاومي/هواوي/أوبو...).
     */
    private fun requestBootReliability() {
        if (!isIgnoringBatteryOpt()) {
            pendingAutostart = true
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(android.net.Uri.parse("package:$packageName"))
                )
                return
            } catch (_: Exception) {
                pendingAutostart = false
            }
        }
        openAutostartSettings()
    }

    /**
     * يفتح صفحة «التشغيل التلقائي» الخاصة بشركة الهاتف إن وُجدت.
     * بعض الواجهات (MIUI وEMUI وColorOS وFuntouchOS) تحجب بث إعادة التشغيل
     * عن التطبيق ما لم يفعّل المستخدم هذه القائمة مرة واحدة.
     */
    private fun openAutostartSettings() {
        val mfr = (Build.MANUFACTURER ?: "").lowercase()
        val candidates = mutableListOf<Intent>()

        if (mfr.contains("xiaomi") || mfr.contains("redmi") || mfr.contains("poco")) {
            candidates += Intent().setClassName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity"
            )
        }
        if (mfr.contains("huawei") || mfr.contains("honor")) {
            candidates += Intent().setClassName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
            )
            candidates += Intent().setClassName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"
            )
        }
        if (mfr.contains("oppo") || mfr.contains("realme") || mfr.contains("oneplus")) {
            candidates += Intent().setClassName(
                "com.coloros.safecenter",
                "com.coloros.safecenter.permission.startup.StartupAppListActivity"
            )
            candidates += Intent().setClassName(
                "com.oppo.safe",
                "com.oppo.safe.permission.startup.StartupAppListActivity"
            )
        }
        if (mfr.contains("vivo")) {
            candidates += Intent().setClassName(
                "com.vivo.permissionmanager",
                "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
            )
        }
        if (mfr.contains("samsung")) {
            candidates += Intent().setClassName(
                "com.samsung.android.sm.ui",
                "com.samsung.android.sm.ui.battery.BatteryActivity"
            )
        }

        for (i in candidates) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(i)
                Toast.makeText(
                    this,
                    "فعّل «التشغيل التلقائي / السماح بالعمل في الخلفية» لهذا التطبيق ثم ارجع",
                    Toast.LENGTH_LONG
                ).show()
                refreshStatus()
                return
            } catch (_: Exception) {}
        }
        // لم تُوجد صفحة خاصة بالشركة — افتح صفحة معلومات التطبيق
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(android.net.Uri.parse("package:$packageName"))
            )
            Toast.makeText(
                this,
                "من «البطارية» اختر: بدون قيود / السماح بالعمل في الخلفية",
                Toast.LENGTH_LONG
            ).show()
        } catch (_: Exception) {}
        refreshStatus()
    }

    // ---------- التسجيل + الإخفاء التلقائي ----------

    private fun onRegisterClicked() {
        val server = etServer.text.toString().trim()
        val code = etCode.text.toString().trim()
        val name = etName.text.toString().trim().ifBlank { Build.MODEL ?: "هاتف أندرويد" }

        if (!server.startsWith("http")) {
            Toast.makeText(this, "عنوان الخادم يجب أن يبدأ بـ http(s)://", Toast.LENGTH_LONG).show()
            return
        }
        if (code.length < 6) {
            Toast.makeText(this, "أدخل كود الاقتران من إعدادات اللوحة", Toast.LENGTH_LONG).show()
            return
        }

        Toast.makeText(this, "جارٍ التسجيل...", Toast.LENGTH_SHORT).show()
        Thread {
            val apiKey = Api.register(server, code, name)
            runOnUiThread {
                if (apiKey != null) {
                    Prefs.save(this, server, apiKey, name)
                    Prefs.setActivated(this, true)
                    Prefs.setPairingCode(this, code) // كلمة مرور فتح التطبيق بعد الإخفاء
                    // تشغيل خدمة المراقبة مباشرة بعد التسجيل
                    BootReceiver.startMonitor(this@SetupActivity)
                    // جدولة الفحص الاحتياطي الدوري (يستمر بعد إعادة تشغيل الجهاز أيضًا)
                    Watchdog.schedule(this@SetupActivity)

                    // خطوة التشغيل بعد إعادة التشغيل — تُطلب تلقائيًا الآن
                    if (!isIgnoringBatteryOpt()) {
                        pendingSuccessDialog = true
                        try {
                            startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                    .setData(android.net.Uri.parse("package:$packageName"))
                            )
                            return@runOnUiThread
                        } catch (_: Exception) {
                            pendingSuccessDialog = false
                        }
                    }
                    showSuccessAndHide()
                } else {
                    Toast.makeText(this, "فشل التسجيل: تحقق من العنوان والكود", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** رسالة النجاح ثم الإخفاء التلقائي للأيقونة */
    private fun showSuccessAndHide() {
        AlertDialog.Builder(this)
            .setTitle("تم التسجيل بنجاح ✓")
            .setMessage(
                "ستُخفى أيقونة التطبيق الآن والمراقبة تعمل في الخلفية.\n\n" +
                    "استمرار المراقبة بعد إعادة تشغيل الهاتف:\n" +
                    "التطبيق سيعمل تلقائيًا بعد أي ريستارت بفضل مستقبِل التشغيل\n" +
                    "والفحص الاحتياطي الدوري (المطلوب فقط: السماح بالعمل في الخلفية).\n\n" +
                    "للرجوع في أي وقت:\n" +
                    "اتصل بـ *#*#7594#*#* أو اضغط ضغطًا طويلًا على عنوان «أذكاري»،\n" +
                    "ثم أدخل الرقم السري (كود الاقتران: ${Prefs.pairingCode(this)}) وستظهر الأيقونة فورًا."
            )
            .setCancelable(false)
            .setPositiveButton("حسنًا — أخفِ الأيقونة") { _, _ ->
                Prefs.setLauncherIconHidden(this@SetupActivity, true)
                // افتح واجهة «أذكاري» الظاهرة للمستخدم
                startActivity(Intent(this@SetupActivity, AdhkarActivity::class.java))
                finish()
            }
            .show()
    }

    // ---------- القائمة (⋮) ----------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "تغيير نوع الجهاز")
        menu.add(0, 2, 0, if (Prefs.hideIcon(this)) "إظهار أيقونة التطبيق" else "إخفاء أيقونة التطبيق")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            1 -> {
                Prefs.clearRole(this)
                startActivity(Intent(this, MainActivity::class.java))
                finish()
                true
            }
            2 -> {
                val willHide = !Prefs.hideIcon(this)
                if (willHide && Prefs.apiKey(this) == null) {
                    Toast.makeText(this, "سجّل الجهاز أولًا قبل الإخفاء", Toast.LENGTH_LONG).show()
                    return true
                }
                AlertDialog.Builder(this)
                    .setTitle(if (willHide) "إخفاء الأيقونة" else "إظهار الأيقونة")
                    .setMessage(
                        if (willHide)
                            "ستختفي الأيقونة والمراقبة تستمر طبيعيًا.\n\nللرجوع: اتصل بـ *#*#7594#*#* أو اضغط ضغطًا طويلًا على عنوان «أذكاري»، ثم أدخل الرقم السري (كود الاقتران)."
                        else "ستعود الأيقونة إلى الشاشة الرئيسية فورًا."
                    )
                    .setPositiveButton("تأكيد") { _, _ ->
                        Prefs.setLauncherIconHidden(this, willHide)
                        Toast.makeText(this, if (willHide) "تم الإخفاء ✓" else "تم الإظهار ✓", Toast.LENGTH_LONG).show()
                        invalidateOptionsMenu()
                        refreshStatus()
                        if (willHide) finish()
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
