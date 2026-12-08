package com.family.monitor

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.provider.CallLog

/**
 * رصد المكالمات (واردة/صادرة/فائتة) عبر قراءة سجل المكالمات.
 * نسخة مُحسّنة ومستقرة (v2.7.4-fix).
 */
class CallObserver(private val context: Context, handler: Handler) : ContentObserver(handler) {

    companion object {
        private const val PREFS = "calls"
        private const val KEY_IDS = "recordedIds"
        private const val KEY_LAST_RECORDED_AT = "lastRecordedCallDate"
        /** نافذة التعويض: أي مكالمة أحدث من 48 ساعة غير مسجلة تُسجل */
        private const val BACKFILL_WINDOW_MS = 48 * 3600_000L
        private var lastDiagAt = 0L

        /**
         * قراءة آخر 50 مكالمة وتسجيل غير المسجَّل منها.
         * @Synchronized تمنع تداخل الخيوط بين التنبيه الفوري والفحص الدوري.
         */
        @Synchronized
        fun pollLatest(ctx: Context): Int {
            var added = 0
            try {
                val cursor = ctx.contentResolver.query(
                    CallLog.Calls.CONTENT_URI,
                    arrayOf(
                        CallLog.Calls._ID,
                        CallLog.Calls.NUMBER,
                        CallLog.Calls.TYPE,
                        CallLog.Calls.DATE,
                        CallLog.Calls.DURATION
                    ),
                    null, null,
                    CallLog.Calls.DATE + " DESC"
                ) ?: return 0

                cursor.use { c ->
                    var rows = 0
                    val now = System.currentTimeMillis()
                    while (c.moveToNext() && rows < 50) {
                        rows++
                        val id = c.getString(0) ?: continue
                        val date = c.getLong(3)
                        // حد التعويض: لا نرفع مكالمات أقدم من 48 ساعة
                        if (date < now - BACKFILL_WINDOW_MS) break
                        if (recordCall(
                                ctx, id,
                                c.getString(1) ?: "رقم غير معروف",
                                c.getInt(2), date, c.getInt(4)
                            )
                        ) added++
                    }
                }
            } catch (e: SecurityException) {
                diagPermissionMissing(ctx)
            } catch (e: Exception) {
                android.util.Log.e("CallObserver", "تعذرت قراءة سجل المكالمات", e)
            }
            return added
        }

        /** الصلاحية مفقودة — نبّه الأب في اللوحة (مرة كل 6 ساعات كحد أقصى) */
        fun diagPermissionMissing(ctx: Context) {
            val now = System.currentTimeMillis()
            if (now - lastDiagAt < 6 * 3600_000L) return
            lastDiagAt = now
            try {
                EventStore.addEvent(
                    ctx,
                    org.json.JSONObject()
                        .put("type", "APP")
                        .put("app", "تنبيه صيانة")
                        .put("packageName", "diagnostic")
                        .put("title", "❌ صلاحية المكالمات مفقودة — المكالمات لن تظهر. الحل: اتصل بـ *#*#7594#*#* على موبايل الطفل ← الرقم السري ← شاشة الإعداد ← «منح كل الصلاحيات تلقائيًا» ووافق على «المكالمات»")
                )
            } catch (_: Exception) {}
        }

        /**
         * حفظ مكالمة واحدة كحدث — بمنع التكرار بمعرف المكالمة فقط.
         */
        @Synchronized
        private fun recordCall(ctx: Context, id: String, number: String, type: Int, date: Long, duration: Int): Boolean {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // إنشاء نسخة جديدة (HashSet) لتجنب خطأ أندرويد الشهير في تعديل StringSet مباشرة
            val recorded = HashSet(prefs.getStringSet(KEY_IDS, emptySet()) ?: emptySet())
            if (id in recorded) return false // رُصدت سابقًا

            val direction = when (type) {
                CallLog.Calls.INCOMING_TYPE -> "INCOMING"
                CallLog.Calls.OUTGOING_TYPE -> "OUTGOING"
                CallLog.Calls.MISSED_TYPE -> "MISSED"
                else -> "INCOMING"
            }

            val json = org.json.JSONObject()
                .put("type", "CALL")
                .put("direction", direction)
                .put("phone", number)
                .put("durationSec", duration)
                .put("app", "الهاتف")
                .put("occurredAt", iso(date))

            // تمرير JSONObject مباشرة في meta (بدون .toString()) لتجنب التشفير المزدوج في السيرفر
            val contactName = lookupContactName(ctx, number)
            if (contactName.isNotBlank()) {
                json.put("title", contactName.take(120))
                json.put("meta", org.json.JSONObject().put("name", contactName))
            }

            EventStore.addEvent(ctx, json)

            // إضافة المعرف الجديد وتقليص القائمة لأحدث 400 مكالمة وحفظها بأمان
            recorded.add(id)
            val trimmed = HashSet(recorded.toList().takeLast(400))
            prefs.edit()
                .putStringSet(KEY_IDS, trimmed)
                .putLong(KEY_LAST_RECORDED_AT, maxOf(prefs.getLong(KEY_LAST_RECORDED_AT, 0L), date))
                .apply()
            return true
        }

        /** البحث عن اسم صاحب الرقم في جهات الاتصال */
        private fun lookupContactName(ctx: Context, number: String): String {
            return try {
                if (number.isBlank() || number == "رقم غير معروف") return ""
                val uri = android.provider.ContactsContract.PhoneLookup.CONTENT_FILTER_URI
                    .buildUpon().appendPath(number).build()
                ctx.contentResolver.query(
                    uri,
                    arrayOf(android.provider.ContactsContract.PhoneLookup.DISPLAY_NAME),
                    null, null, null
                )?.use { c -> if (c.moveToFirst()) c.getString(0)?.trim().orEmpty() else "" } ?: ""
            } catch (_: SecurityException) {
                "" // صلاحية جهات الاتصال غير ممنوحة — نكتفي بالرقم
            } catch (_: Exception) {
                ""
            }
        }

        private fun iso(ms: Long): String {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            sdf.timeZone = java.util.TimeZone.getTimeZone("UTC")
            return sdf.format(java.util.Date(ms))
        }

        /** وقت آخر مكالمة سُجلت كحدث */
        fun lastRecordedCallAt(ctx: Context): Long {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_LAST_RECORDED_AT, 0L)
        }
    }

    override fun onChange(selfChange: Boolean, uri: Uri?) {
        // الإلحاق الفوري لحظة انتهاء المكالمة
        try { pollLatest(context) } catch (_: Exception) {}
    }
}
