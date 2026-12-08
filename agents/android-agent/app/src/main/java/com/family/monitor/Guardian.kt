package com.family.monitor

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings

/**
 * حارس وضع البحث الهجين (v2.7.1): مساران في تطبيق واحد — يختار تلقائيًا.
 *
 * الخلفية التجريبية:
 *  - على الأجهزة العادية: أمرا الكمبيوتر (pm grant لـ WRITE_SECURE_SETTINGS
 *    + appops set للوصول للاستخدام) يعملان، فيدار رصد البحث تلقائيًا بالكامل:
 *    الخدمة تُفعَّل على «سطح البحث» فقط (كل المتصفحات + تطبيق جوجل) وتُوقف
 *    في كل الحالات الأخرى، فتعمل انستاباي طبيعيًا ولا يضيع أي بحث.
 *  - على أجهزة Family Link (تجربة 2 ديسمبر 2026): جوجل تسقط صلاحيات shell
 *    (فشل الأمرين بـ SecurityException لـ uid 2000) كحماية مضادة لبرامج
 *    المراقبة المسيئة — فيعمل المسار اليدوي بدون أي صلاحيات: الأب يفعّل
 *    من شاشة إمكانية الوصول، والخدمة توقف نفسها تلقائيًا عند فتح أي تطبيق
 *    مالي (disableSelf).
 *
 * بعد إزالة رقابة Family Link من الجهاز وإعادة تشغيله يصبح المسار التلقائي
 * متاحًا: يُنفَّذ الأمران من الكمبيوتر ثم «تحقق الآن» في التطبيق.
 */
object Guardian {

    @Volatile
    private var appContext: Context? = null

    /**
     * v2.7.4 — «إشعار بانتظار الرد»: عند وصول إشعار واتساب/ماسنجر نسلّح خدمة
     * القراءة وقائيًا (الطفل سيفتح التطبيق خلال ثوانٍ للرد)، وتبقى مسلّحة
     * دقيقتين حتى لو كانت الشاشة مطفأة — يقتل أهم سبب لضياع الرسائل الصادرة:
     * فجوة ربط الخدمة بعد فتح التطبيق.
     */
    @Volatile
    var pendingChatUntil: Long = 0L

    fun init(ctx: Context) {
        if (appContext == null) appContext = ctx.applicationContext
    }

    /** اسم خدمتنا بصيغة إعدادات النظام (ComponentName مفلطح) */
    private fun ourService(ctx: Context): String =
        ComponentName(ctx.packageName, UrlAccessibilityService::class.java.name)
            .flattenToString()

    /** هل يمكن كتابة إعدادات النظام؟ (WRITE_SECURE_SETTINGS — أمر الكمبيوتر الأول) */
    fun canWrite(): Boolean {
        val ctx = appContext ?: return false
        return ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED
    }

    /** هل «الوصول إلى بيانات الاستخدام» ممنوح؟ (appops — أمر الكمبيوتر الثاني) */
    fun hasUsageAccess(): Boolean {
        val ctx = appContext ?: return false
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** الوضع التلقائي الجاهز = الأمران معًا */
    fun isAutoMode(ctx: Context): Boolean = canWrite() && hasUsageAccess()

    /** هل رصد البحث مفعّل الآن؟ (قراءة الإعداد مسموحة لكل التطبيقات) */
    fun isArmed(ctx: Context): Boolean {
        val current = Settings.Secure.getString(
            ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return current.split(":").contains(ourService(ctx))
    }

    /**
     * [المسار التلقائي] تفعيل/إيقاف الخدمة بكتابة إعدادات النظام مباشرة.
     * يحافظ على خدمات المستخدم الأخرى (مثل TalkBack إن وُجدت).
     * لا يكتب شيئًا إذا كانت القائمة بالحالة المطلوبة بالفعل.
     */
    fun setEnabled(enable: Boolean): Boolean {
        val ctx = appContext ?: return false
        if (!canWrite()) return false
        return try {
            val resolver = ctx.contentResolver
            val mine = ourService(ctx)
            val current = Settings.Secure.getString(
                resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: ""
            val others = current.split(":").filter { it.isNotBlank() && it != mine }
            val joined = if (enable) (others + mine).joinToString(":") else others.joinToString(":")
            if (joined == current) return true // الحالة المطلوبة قائمة — لا كتابة
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, joined)
            if (enable) {
                // بعض الواجهات تشترط هذا المفتاح لتشغيل أي خدمة إمكانية وصول
                Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * [المسار اليدوي] إيقاف ذاتي فوري لحظة ظهور نافذة تطبيق مالي: مكافئ
     * لإلغاء التفعيل من الإعدادات — يعمل بدون أي صلاحية، فتجد انستاباي
     * الخدمة غير مفعّلة من محاولتها التالية للفتح.
     */
    fun disarmAndRecord(service: AccessibilityService, reason: String) {
        val ctx = service.applicationContext ?: return
        try {
            EventStore.addEvent(
                ctx,
                org.json.JSONObject()
                    .put("type", "APP")
                    .put("app", "تنبيه صيانة")
                    .put("packageName", "diagnostic")
                    .put("title", "رصد البحث أوقف نفسه تلقائيًا ($reason) — انستاباي ستعمل من محاولتها التالية. لإعادة التفعيل بعد الخصم: زر «رصد البحث اليدوي» في التطبيق")
            )
        } catch (_: Exception) {}
        try {
            service.disableSelf()
        } catch (_: Exception) {}
    }
}
