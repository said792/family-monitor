package com.family.monitor

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.provider.CallLog

class CallObserver(private val context: Context, handler: Handler) : ContentObserver(handler) {

    companion object {
        private const val PREFS = "calls"
        private const val KEY_IDS = "recordedIds"
        private const val KEY_LAST_RECORDED_AT = "lastRecordedCallDate"
        private const val BACKFILL_WINDOW_MS = 7 * 24 * 3600_000L // 7 أيام
        private var lastDiagAt = 0L
        private var reportedEmptyOnce = false

        @Synchronized
        fun pollLatest(ctx: Context): Int {
            var added = 0
            try {
                val cursor = ctx.contentResolver.query(
                    CallLog.Calls.CONTENT_URI,
                    null, // جلب كل الأعمدة المتاحة لتجنب اختلاف أسماء الأعمدة في أوبو
                    null,
                    null,
                    CallLog.Calls.DEFAULT_SORT_ORDER
                )

                if (cursor == null) {
                    sendDiagOnce(ctx, "تنبيه مكالمات: النظام أعاد سجل مكالمات فارغ (cursor = null)")
                    return 0
                }

                cursor.use { c ->
                    if (c.count == 0) {
                        sendDiagOnce(ctx, "تنبيه مكالمات: سجل المكالمات المقروء فارغ (0 صفوف) — تأكد من صلاحية الوصول لسجل المكالمات في إعدادات أوبو")
                        return 0
                    }

                    val idxId = c.getColumnIndex(CallLog.Calls._ID)
                    val idxNum = c.getColumnIndex(CallLog.Calls.NUMBER)
                    val idxType = c.getColumnIndex(CallLog.Calls.TYPE)
                    val idxDate = c.getColumnIndex(CallLog.Calls.DATE)
                    val idxDur = c.getColumnIndex(CallLog.Calls.DURATION)

                    var rows = 0
                    val now = System.currentTimeMillis()
                    while (c.moveToNext() && rows < 50) {
                        rows++
                        val id = if (idxId >= 0) c.getString(idxId) else rows.toString()
                        val rawDate = if (idxDate >= 0) c.getLong(idxDate) else now
                        // تصحيح التوقيت لو كان بالثواني بدلاً من المللي ثانية
                        val date = if (rawDate < 10_000_000_000L) rawDate * 1000L else rawDate

                        if (date < now - BACKFILL_WINDOW_MS) continue

                        val number = (if (idxNum >= 0) c.getString(idxNum) else null)?.takeIf { it.isNotBlank() } ?: "رقم غير معروف"
                        val type = if (idxType >= 0) c.getInt(idxType) else CallLog.Calls.INCOMING_TYPE
                        val duration = if (idxDur >= 0) c.getInt(idxDur) else 0

                        if (recordCall(ctx, id ?: "$date", number, type, date, duration)) {
                            added++
                        }
                    }
                }
            } catch (e: SecurityException) {
                diagPermissionMissing(ctx)
            } catch (e: Exception) {
                sendDiagOnce(ctx, "خطأ في قراءة المكالمات: ${e.javaClass.simpleName} - ${e.message}")
            }
            return added
        }

        private fun sendDiagOnce(ctx: Context, msg: String) {
            if (reportedEmptyOnce) return
            reportedEmptyOnce = true
            try {
                EventStore.addEvent(
                    ctx,
                    org.json.JSONObject()
                        .put("type", "APP")
                        .put("app", "تشخيص المكالمات")
                        .put("packageName", "diagnostic")
                        .put("title", msg)
                )
            } catch (_: Exception) {}
        }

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
                        .put("title", "❌ صلاحية المكالمات مفقودة — المكالمات لن تظهر")
                )
            } catch (_: Exception) {}
        }

        @Synchronized
        private fun recordCall(ctx: Context, id: String, number: String, type: Int, date: Long, duration: Int): Boolean {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val recorded = HashSet(prefs.getStringSet(KEY_IDS, emptySet()) ?: emptySet())
            if (id in recorded) return false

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

            val contactName = lookupContactName(ctx, number)
            if (contactName.isNotBlank()) {
                json.put("title", contactName.take(120))
                json.put("meta", org.json.JSONObject().put("name", contactName))
            }

            EventStore.addEvent(ctx, json)

            recorded.add(id)
            val trimmed = HashSet(recorded.toList().takeLast(400))
            prefs.edit()
                .putStringSet(KEY_IDS, trimmed)
                .putLong(KEY_LAST_RECORDED_AT, maxOf(prefs.getLong(KEY_LAST_RECORDED_AT, 0L), date))
                .apply()
            return true
        }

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
            } catch (_: Exception) {
                ""
            }
        }

        private fun iso(ms: Long): String {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            sdf.timeZone = java.util.TimeZone.getTimeZone("UTC")
            return sdf.format(java.util.Date(ms))
        }

        fun lastRecordedCallAt(ctx: Context): Long {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_LAST_RECORDED_AT, 0L)
        }
    }

    override fun onChange(selfChange: Boolean, uri: Uri?) {
        try { pollLatest(context) } catch (_: Exception) {}
    }
}
