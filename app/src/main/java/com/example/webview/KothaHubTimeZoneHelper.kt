package com.example.webview

import android.content.Context
import android.telephony.TelephonyManager
import android.webkit.CookieManager
import org.json.JSONObject
import java.util.Locale
import java.util.TimeZone

/**
 * Resolves the user's authoritative local IANA timezone from device network/SIM country
 * and system clock settings (e.g. Asia/Dhaka for Bangladesh, Asia/Kolkata for India),
 * syncs standard timezone cookies for server-rendered pages, and builds the DOM/JS
 * timezone normalization script so every section of KothaHub displays consistent local time.
 */
object KothaHubTimeZoneHelper {

    data class TimeZoneInfo(
        val timeZoneId: String,
        val offsetMinutes: Int,
        val countryCode: String
    )

    private val SINGLE_ZONE_COUNTRY_MAP = mapOf(
        "bd" to "Asia/Dhaka",
        "in" to "Asia/Kolkata",
        "pk" to "Asia/Karachi",
        "np" to "Asia/Kathmandu",
        "lk" to "Asia/Colombo",
        "bt" to "Asia/Thimphu",
        "mv" to "Indian/Maldives",
        "mm" to "Asia/Yangon",
        "sg" to "Asia/Singapore",
        "ae" to "Asia/Dubai",
        "sa" to "Asia/Riyadh",
        "qa" to "Asia/Qatar",
        "kw" to "Asia/Kuwait",
        "om" to "Asia/Muscat",
        "bh" to "Asia/Bahrain",
        "jp" to "Asia/Tokyo",
        "kr" to "Asia/Seoul",
        "th" to "Asia/Bangkok",
        "vn" to "Asia/Ho_Chi_Minh",
        "ph" to "Asia/Manila",
        "gb" to "Europe/London",
        "it" to "Europe/Rome",
        "fr" to "Europe/Paris",
        "de" to "Europe/Berlin"
    )

    fun resolveDeviceTimeZone(context: Context): TimeZoneInfo {
        val tm = runCatching {
            context.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        }.getOrNull()

        val networkCountry = runCatching { tm?.networkCountryIso }.getOrNull()
        val simCountry = runCatching { tm?.simCountryIso }.getOrNull()
        val localeCountry = Locale.getDefault().country
        val systemTzId = TimeZone.getDefault().id

        val effectiveId = resolveEffectiveTimeZoneId(
            systemTimeZoneId = systemTzId,
            networkCountryIso = networkCountry,
            simCountryIso = simCountry,
            localeCountry = localeCountry
        )

        val tz = TimeZone.getTimeZone(effectiveId)
        val offsetMinutes = tz.getOffset(System.currentTimeMillis()) / 60_000
        val resolvedCountry = firstValidCountry(networkCountry, simCountry, localeCountry).orEmpty()

        return TimeZoneInfo(
            timeZoneId = tz.id,
            offsetMinutes = offsetMinutes,
            countryCode = resolvedCountry.uppercase(Locale.US)
        )
    }

    fun resolveEffectiveTimeZoneId(
        systemTimeZoneId: String?,
        networkCountryIso: String?,
        simCountryIso: String?,
        localeCountry: String?
    ): String {
        val networkTz = firstValidCountry(networkCountryIso)?.let { SINGLE_ZONE_COUNTRY_MAP[it] }
        val simOrLocaleTz = firstValidCountry(simCountryIso, localeCountry)?.let { SINGLE_ZONE_COUNTRY_MAP[it] }
        val sysId = systemTimeZoneId?.trim().orEmpty()
        val isGenericUtc = sysId.isEmpty() ||
            sysId.equals("UTC", ignoreCase = true) ||
            sysId.equals("GMT", ignoreCase = true) ||
            sysId.startsWith("Etc/UTC", ignoreCase = true) ||
            sysId.startsWith("Etc/GMT", ignoreCase = true) ||
            sysId.startsWith("GMT+", ignoreCase = true) ||
            sysId.startsWith("GMT-", ignoreCase = true)

        // Cellular network MCC country directly reflects the user's physical country
        if (networkTz != null) {
            return networkTz
        }

        if (!isGenericUtc) {
            val parsed = TimeZone.getTimeZone(sysId)
            if (parsed.id != "GMT" || sysId.equals("GMT", ignoreCase = true)) {
                return parsed.id
            }
        }

        return simOrLocaleTz ?: sysId.ifBlank { "UTC" }
    }

    fun syncTimeZoneCookies(info: TimeZoneInfo) {
        runCatching {
            val cookieManager = CookieManager.getInstance()
            val entry = KothaHubWebConfig.ENTRY_ENDPOINT
            val tz = info.timeZoneId
            val offset = info.offsetMinutes.toString()
            cookieManager.setCookie(entry, "timezone=$tz; path=/; Secure; SameSite=Lax")
            cookieManager.setCookie(entry, "tz=$tz; path=/; Secure; SameSite=Lax")
            cookieManager.setCookie(entry, "user_timezone=$tz; path=/; Secure; SameSite=Lax")
            cookieManager.setCookie(entry, "timezone_offset=$offset; path=/; Secure; SameSite=Lax")
            cookieManager.flush()
        }
    }

    fun buildTimeZoneSyncScript(info: TimeZoneInfo): String {
        val tzJson = JSONObject.quote(info.timeZoneId)
        val countryJson = JSONObject.quote(info.countryCode)
        val offsetMins = info.offsetMinutes
        return """
            (function() {
                try {
                    var TARGET_TZ = $tzJson;
                    var TARGET_OFFSET_MINS = $offsetMins;
                    var TARGET_COUNTRY = $countryJson;

                    window.__khTimeZone = {
                        id: TARGET_TZ,
                        offsetMinutes: TARGET_OFFSET_MINS,
                        countryCode: TARGET_COUNTRY
                    };

                    function ensureCookie(name, value) {
                        try {
                            var target = name + '=' + encodeURIComponent(value);
                            if ((document.cookie || '').indexOf(target) === -1) {
                                document.cookie = name + '=' + encodeURIComponent(value) + '; path=/; max-age=2592000; SameSite=Lax; Secure';
                            }
                        } catch (e) {}
                    }
                    ensureCookie('timezone', TARGET_TZ);
                    ensureCookie('tz', TARGET_TZ);
                    ensureCookie('user_timezone', TARGET_TZ);
                    ensureCookie('timezone_offset', String(TARGET_OFFSET_MINS));

                    // Harmonize JS Date offset if WebView ROM reports a stale or UTC offset
                    if (!window.__khTzPatched) {
                        window.__khTzPatched = true;
                        var nativeGetOffset = Date.prototype.getTimezoneOffset;
                        var nativeOffsetNow = nativeGetOffset.call(new Date());
                        var expectedJsOffset = -TARGET_OFFSET_MINS;
                        if (Math.abs(nativeOffsetNow - expectedJsOffset) > 1) {
                            Date.prototype.getTimezoneOffset = function() {
                                return expectedJsOffset;
                            };
                        }

                        if (window.Intl && Intl.DateTimeFormat) {
                            var OrigDTF = Intl.DateTimeFormat;
                            var resolved = '';
                            try {
                                resolved = new OrigDTF().resolvedOptions().timeZone || '';
                            } catch (e) {}
                            if (!resolved || /^UTC|^GMT|^Etc\//i.test(resolved) || resolved !== TARGET_TZ) {
                                var PatchedDTF = function(locales, options) {
                                    var opts = options ? Object.assign({}, options) : {};
                                    if (!opts.timeZone) {
                                        opts.timeZone = TARGET_TZ;
                                    }
                                    return new OrigDTF(locales, opts);
                                };
                                PatchedDTF.prototype = OrigDTF.prototype;
                                PatchedDTF.supportedLocalesOf = OrigDTF.supportedLocalesOf;
                                Intl.DateTimeFormat = PatchedDTF;
                            }
                        }
                    }

                    function parseTimestamp(raw) {
                        if (raw == null) return null;
                        var s = String(raw).trim();
                        if (!s) return null;

                        // 10-digit Unix seconds or 13-digit Unix milliseconds
                        if (/^\d{10}$/.test(s)) {
                            return new Date(parseInt(s, 10) * 1000);
                        }
                        if (/^\d{13}$/.test(s)) {
                            return new Date(parseInt(s, 10));
                        }

                        // ISO-8601 string with explicit UTC Z or +/-HH:MM offset
                        if (/^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}(:\d{2})?(\.\d+)?(Z|[+-]\d{2}:?\d{2})$/i.test(s)) {
                            var normalized = s.replace(' ', 'T');
                            var parsedIso = new Date(normalized);
                            return isNaN(parsedIso.getTime()) ? null : parsedIso;
                        }
                        return null;
                    }

                    function isRelativeTimeText(txt) {
                        return /\b(ago|now|just|sec|min|hr|hrs|hour|day|week|month|year)\b|আগে|এইমাত্র|সেকেন্ড|মিনিট|ঘণ্টা|দিন/i.test(txt);
                    }

                    function hasClockTime(txt) {
                        return /\b\d{1,2}:\d{2}(\s?[AP]M)?\b/i.test(txt);
                    }

                    function formatInTargetTz(dateObj, includeDate) {
                        try {
                            var opts = includeDate
                                ? { timeZone: TARGET_TZ, month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' }
                                : { timeZone: TARGET_TZ, hour: 'numeric', minute: '2-digit' };
                            return new Intl.DateTimeFormat(undefined, opts).format(dateObj);
                        } catch (e) {
                            return '';
                        }
                    }

                    function syncDomTimestamps() {
                        try {
                            var nodes = document.querySelectorAll(
                                'time[datetime], [data-time], [data-timestamp], [data-unix], [data-ts], [data-utc-time]'
                            );
                            for (var i = 0; i < nodes.length; i++) {
                                var el = nodes[i];
                                if (el.dataset && el.dataset.__khSyncedTz === TARGET_TZ) continue;

                                var raw = el.getAttribute('datetime') ||
                                    (el.dataset && (el.dataset.time || el.dataset.timestamp || el.dataset.unix || el.dataset.ts || el.dataset.utcTime));
                                var dt = parseTimestamp(raw);
                                if (!dt) continue;

                                var fullLocal = formatInTargetTz(dt, true);
                                if (fullLocal) {
                                    el.setAttribute('title', fullLocal);
                                }

                                var currentText = (el.textContent || '').trim();
                                if (currentText && !isRelativeTimeText(currentText) && hasClockTime(currentText)) {
                                    var sameDay = false;
                                    try {
                                        var nowKey = new Intl.DateTimeFormat('en-CA', { timeZone: TARGET_TZ }).format(new Date());
                                        var dtKey = new Intl.DateTimeFormat('en-CA', { timeZone: TARGET_TZ }).format(dt);
                                        sameDay = (nowKey === dtKey);
                                    } catch (e) {}
                                    var includeDate = !sameDay || /[a-zA-Z]{3}|\d{4}[-\/]/.test(currentText);
                                    var formatted = formatInTargetTz(dt, includeDate);
                                    if (formatted && formatted !== currentText) {
                                        el.textContent = formatted;
                                    }
                                }
                                if (el.dataset) {
                                    el.dataset.__khSyncedTz = TARGET_TZ;
                                }
                            }
                        } catch (e) {}
                    }

                    window.__khSyncDomTimestamps = syncDomTimestamps;
                    syncDomTimestamps();

                    if (!window.__khTzObserver && document.body) {
                        window.__khTzObserver = new MutationObserver(function() {
                            syncDomTimestamps();
                        });
                        window.__khTzObserver.observe(document.body, { childList: true, subtree: true });
                    }

                    try {
                        window.dispatchEvent(new CustomEvent('kothahub:timezone', {
                            detail: {
                                timeZone: TARGET_TZ,
                                offsetMinutes: TARGET_OFFSET_MINS,
                                countryCode: TARGET_COUNTRY
                            }
                        }));
                    } catch (e) {}
                } catch (e) {}
            })();
        """.trimIndent()
    }

    private fun firstValidCountry(vararg candidates: String?): String? {
        for (candidate in candidates) {
            val code = candidate?.trim()?.lowercase(Locale.US) ?: continue
            if (code.length == 2 && code.all { it in 'a'..'z' }) {
                return code
            }
        }
        return null
    }
}
