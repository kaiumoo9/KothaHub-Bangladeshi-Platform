package com.example.webview

import android.content.Context
import android.webkit.JavascriptInterface
import com.example.notifications.KothaHubNotificationManager
import com.example.notifications.KothaHubNotificationStateStore
import com.example.permissions.ContactsHelper

/**
 * Bridges Web Notifications, Service Worker notifications, fetch/XHR polling payloads,
 * live KothaHub DOM alerts, device timezone, and permission-gated contacts to Android native APIs.
 */
class KothaHubNotificationBridge(
    private val context: Context,
    private val notificationManager: KothaHubNotificationManager,
    private val contactsHelper: ContactsHelper,
    private val stateStore: KothaHubNotificationStateStore
) {

    @JavascriptInterface
    fun isPermissionGranted(): Boolean {
        return notificationManager.hasNotificationPermission()
    }

    @JavascriptInterface
    fun getTimeZoneId(): String {
        return KothaHubTimeZoneHelper.resolveDeviceTimeZone(context).timeZoneId
    }

    @JavascriptInterface
    fun getTimeZoneOffsetMinutes(): Int {
        return KothaHubTimeZoneHelper.resolveDeviceTimeZone(context).offsetMinutes
    }

    @JavascriptInterface
    fun getCountryCode(): String {
        return KothaHubTimeZoneHelper.resolveDeviceTimeZone(context).countryCode
    }

    @JavascriptInterface
    fun hasContactsPermission(): Boolean {
        return contactsHelper.hasContactsPermission()
    }

    @JavascriptInterface
    fun getContactsPreviewJson(): String {
        return contactsHelper.getContactsJson()
    }

    @JavascriptInterface
    fun registerApiEndpoint(apiUrl: String?, pageUrl: String?) {
        if (!apiUrl.isNullOrBlank()) {
            if (apiUrl.contains("friend", ignoreCase = true) || apiUrl.contains("request", ignoreCase = true)) {
                stateStore.saveDiscoveredFriendApiEndpoint(apiUrl)
            } else {
                stateStore.saveDiscoveredApiEndpoint(apiUrl)
            }
        }
        if (!pageUrl.isNullOrBlank()) {
            stateStore.saveNotificationsPageUrl(pageUrl)
        }
    }

    @JavascriptInterface
    fun getStoredUnreadBaseline(): Int {
        return stateStore.getLastUnreadCount()
    }

    @JavascriptInterface
    fun getStoredFriendBaseline(): Int {
        return stateStore.getLastFriendRequestCount()
    }

    @JavascriptInterface
    fun ensureBaselineInitialized() {
        if (stateStore.getLastUnreadCount() < 0) {
            stateStore.setLastUnreadCount(0)
        }
        if (stateStore.getLastFriendRequestCount() < 0) {
            stateStore.setLastFriendRequestCount(0)
        }
    }

    @JavascriptInterface
    fun updateUnreadBaseline(count: Int) {
        if (count >= 0) {
            stateStore.setLastUnreadCount(count)
        }
    }

    @JavascriptInterface
    fun updateFriendBaseline(count: Int) {
        if (count >= 0) {
            stateStore.setLastFriendRequestCount(count)
        }
    }

    @JavascriptInterface
    fun markNotificationKeySeen(key: String?) {
        if (!key.isNullOrBlank()) {
            stateStore.markNotificationKeysSeen(listOf(key))
        }
    }

    @JavascriptInterface
    fun postNotification(
        title: String?,
        body: String?,
        categoryHint: String?,
        targetUrl: String?
    ) {
        notificationManager.showHeadsUpNotification(
            rawTitle = title,
            rawBody = body,
            categoryHint = categoryHint,
            targetUrl = targetUrl
        )
    }

    companion object {
        val NOTIFICATION_HOOK_SCRIPT: String = """
            (function() {
                if (window.__kothaHubNotifHooked) return;
                window.__kothaHubNotifHooked = true;

                var seenNotifKeys = Object.create(null);
                var hasBaselinePayload = false;
                var lastKnownTitleCount = (function() {
                    try {
                        if (window.KothaHubAndroid && window.KothaHubAndroid.getStoredUnreadBaseline) {
                            return window.KothaHubAndroid.getStoredUnreadBaseline();
                        }
                    } catch (e) {}
                    return -1;
                })();
                if (lastKnownTitleCount >= 0) {
                    hasBaselinePayload = true;
                }

                function forwardToNative(title, options, categoryHint) {
                    try {
                        if (!window.KothaHubAndroid) return;
                        var opts = options || {};
                        var body = opts.body || opts.message || '';
                        var targetUrl = (opts.data && opts.data.url) || opts.url || window.location.href;
                        window.KothaHubAndroid.postNotification(
                            String(title || ''),
                            String(body || ''),
                            String(categoryHint || opts.tag || ''),
                            String(targetUrl || '')
                        );
                    } catch (e) {}
                }

                function looksRelevantUrl(url) {
                    if (!url) return false;
                    var lower = String(url).toLowerCase();
                    return /notif|friend|alert|message|chat|unread|like|comment|video|admin|poll|activity|badge|api|ajax/.test(lower);
                }

                function isNotificationEndpointUrl(url) {
                    if (!url) return false;
                    var lower = String(url).toLowerCase();
                    return /notif|alert|unread|friend.*request|get_notif|fetch_notif/.test(lower);
                }

                function resolveUrl(url) {
                    try {
                        return new URL(String(url), window.location.href).toString();
                    } catch (e) {
                        return String(url || '');
                    }
                }

                function extractItemsArray(obj) {
                    if (!obj) return null;
                    if (Array.isArray(obj)) return obj;
                    var keys = ['notifications', 'alerts', 'friend_requests', 'requests', 'items', 'data'];
                    for (var i = 0; i < keys.length; i++) {
                        if (Array.isArray(obj[keys[i]])) return obj[keys[i]];
                    }
                    if (obj.data && typeof obj.data === 'object') {
                        for (var j = 0; j < keys.length; j++) {
                            if (Array.isArray(obj.data[keys[j]])) return obj.data[keys[j]];
                        }
                    }
                    return null;
                }

                function extractUnreadCount(obj) {
                    if (!obj || typeof obj !== 'object') return -1;
                    var keys = ['unread_count', 'unread', 'notification_count', 'notif_count', 'total_unread'];
                    for (var i = 0; i < keys.length; i++) {
                        var v = obj[keys[i]];
                        if (typeof v === 'number' && v >= 0) return v;
                        if (typeof v === 'string' && /^\d+$/.test(v)) return parseInt(v, 10);
                    }
                    if (obj.data && typeof obj.data === 'object') {
                        for (var j = 0; j < keys.length; j++) {
                            var dv = obj.data[keys[j]];
                            if (typeof dv === 'number' && dv >= 0) return dv;
                            if (typeof dv === 'string' && /^\d+$/.test(dv)) return parseInt(dv, 10);
                        }
                    }
                    return -1;
                }

                function processJsonPayload(url, rawText) {
                    try {
                        if (!rawText || typeof rawText !== 'string') return;
                        var trimmed = rawText.trim();
                        if (!trimmed || (trimmed[0] !== '{' && trimmed[0] !== '[')) return;
                        var parsed = JSON.parse(trimmed);
                        var items = extractItemsArray(parsed);
                        var unreadCount = extractUnreadCount(parsed);

                        if ((items || unreadCount >= 0) && isNotificationEndpointUrl(url) && window.KothaHubAndroid) {
                            window.KothaHubAndroid.registerApiEndpoint(resolveUrl(url), window.location.href);
                        }

                        if (items && items.length > 0) {
                            var unreadSeenInList = 0;
                            var alerted = 0;
                            for (var i = 0; i < items.length; i++) {
                                var item = items[i];
                                if (!item || typeof item !== 'object') continue;
                                var isRead = item.is_read === true || item.read === true || item.seen === true || item.is_read === 1 || item.seen === 1;
                                if (isRead) continue;

                                var body = String(item.message || item.body || item.text || item.description || item.content || item.title || '').trim();
                                if (!body) continue;
                                var title = String(item.title || item.sender_name || item.actor_name || item.user_name || item.name || '').trim();
                                var hint = String(item.type || item.category || item.event || 'social').trim();
                                var key = String(item.id || item.notification_id || item.request_id || (title + '|' + body));
                                unreadSeenInList++;

                                if (!seenNotifKeys[key]) {
                                    seenNotifKeys[key] = true;
                                    if (window.KothaHubAndroid) {
                                        window.KothaHubAndroid.markNotificationKeySeen(key);
                                    }
                                    if (hasBaselinePayload && alerted < 4) {
                                        var target = item.url || item.link || item.target_url || window.location.href;
                                        forwardToNative(title, { body: body, url: target }, hint);
                                        alerted++;
                                    }
                                }
                            }
                            hasBaselinePayload = true;
                            if (window.KothaHubAndroid) {
                                window.KothaHubAndroid.updateUnreadBaseline(unreadCount >= 0 ? unreadCount : unreadSeenInList);
                            }
                        } else if (unreadCount >= 0 && window.KothaHubAndroid) {
                            window.KothaHubAndroid.updateUnreadBaseline(unreadCount);
                        }
                    } catch (e) {}
                }

                // Register notifications page URL automatically if user navigates there
                try {
                    if (/notif|alert/i.test(window.location.href) && window.KothaHubAndroid) {
                        window.KothaHubAndroid.registerApiEndpoint('', window.location.href);
                    }
                } catch (e) {}

                // 1. Bridge standard Web Notification API calls into Android heads-up banners
                try {
                    var NativeWebNotification = function(title, options) {
                        forwardToNative(title, options, 'web_notification');
                        this.title = title;
                        this.body = (options && options.body) || '';
                        this.close = function() {};
                    };
                    Object.defineProperty(NativeWebNotification, 'permission', {
                        get: function() {
                            return (window.KothaHubAndroid && window.KothaHubAndroid.isPermissionGranted())
                                ? 'granted'
                                : 'default';
                        }
                    });
                    NativeWebNotification.requestPermission = function(cb) {
                        var status = (window.KothaHubAndroid && window.KothaHubAndroid.isPermissionGranted())
                            ? 'granted'
                            : 'denied';
                        if (typeof cb === 'function') cb(status);
                        return Promise.resolve(status);
                    };
                    window.Notification = NativeWebNotification;
                } catch (e) {}

                // 2. Hook ServiceWorkerRegistration.showNotification if available
                try {
                    if (window.ServiceWorkerRegistration && ServiceWorkerRegistration.prototype.showNotification) {
                        var origShow = ServiceWorkerRegistration.prototype.showNotification;
                        ServiceWorkerRegistration.prototype.showNotification = function(title, options) {
                            forwardToNative(title, options, 'push_notification');
                            return origShow.apply(this, arguments);
                        };
                    }
                } catch (e) {}

                // 3. Intercept fetch responses to discover live API endpoints and forward new alerts immediately
                try {
                    if (typeof window.fetch === 'function') {
                        var origFetch = window.fetch;
                        window.fetch = function(input, init) {
                            var reqUrl = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                            return origFetch.apply(this, arguments).then(function(response) {
                                try {
                                    if (response && response.ok && looksRelevantUrl(reqUrl)) {
                                        response.clone().text().then(function(txt) {
                                            processJsonPayload(reqUrl, txt);
                                        }).catch(function() {});
                                    }
                                } catch (e) {}
                                return response;
                            });
                        };
                    }
                } catch (e) {}

                // 4. Intercept XMLHttpRequest for PHP/AJAX notification polling
                try {
                    var origXhrOpen = XMLHttpRequest.prototype.open;
                    var origXhrSend = XMLHttpRequest.prototype.send;
                    XMLHttpRequest.prototype.open = function(method, url) {
                        this.__khUrl = url ? String(url) : '';
                        return origXhrOpen.apply(this, arguments);
                    };
                    XMLHttpRequest.prototype.send = function() {
                        var xhr = this;
                        var reqUrl = xhr.__khUrl || '';
                        if (looksRelevantUrl(reqUrl)) {
                            xhr.addEventListener('load', function() {
                                try {
                                    if (xhr.status >= 200 && xhr.status < 300 && typeof xhr.responseText === 'string') {
                                        processJsonPayload(reqUrl, xhr.responseText);
                                    }
                                } catch (e) {}
                            });
                        }
                        return origXhrSend.apply(this, arguments);
                    };
                } catch (e) {}

                // 5. Observe newly arriving in-page toast/badge/title alerts after initial hydration
                setTimeout(function() {
                    try {
                        var isAuthPageNow = /\/reg\/|register|signup|login|signin|verify|otp|password|reset/i.test(window.location.href || '');
                        if (!isAuthPageNow && window.KothaHubAndroid && window.KothaHubAndroid.ensureBaselineInitialized) {
                            window.KothaHubAndroid.ensureBaselineInitialized();
                        }

                        var storedNotif = (window.KothaHubAndroid && window.KothaHubAndroid.getStoredUnreadBaseline)
                            ? window.KothaHubAndroid.getStoredUnreadBaseline()
                            : -1;
                        var storedFriend = (window.KothaHubAndroid && window.KothaHubAndroid.getStoredFriendBaseline)
                            ? window.KothaHubAndroid.getStoredFriendBaseline()
                            : -1;

                        var lastNotifBadge = storedNotif;
                        var lastFriendBadge = storedFriend;
                        var lastMsgBadge = -1;

                        function checkTitleCount() {
                            var match = (document.title || '').match(/^\s*\((\d+)\)/);
                            var count = match ? parseInt(match[1], 10) : 0;
                            if (lastKnownTitleCount >= 0 && count > lastKnownTitleCount) {
                                forwardToNative('KothaHub Notification', {
                                    body: 'You have ' + (count - lastKnownTitleCount) + ' new notification(s).'
                                }, 'social');
                            }
                            lastKnownTitleCount = count;
                            if (window.KothaHubAndroid) {
                                window.KothaHubAndroid.updateUnreadBaseline(count);
                            }
                        }

                        function scanBadges() {
                            var badges = document.querySelectorAll(
                                '[id*="notif" i], [class*="notif" i], [aria-label*="notification" i], [aria-label*="friend" i], [aria-label*="message" i], [data-count], [data-badge], .badge'
                            );
                            badges.forEach(function(el) {
                                var label = (
                                    (el.getAttribute('aria-label') || '') + ' ' +
                                    (el.id || '') + ' ' +
                                    (typeof el.className === 'string' ? el.className : '')
                                ).toLowerCase();
                                var rawVal = el.getAttribute('data-count') || el.getAttribute('data-badge') || (el.innerText || '');
                                var numMatch = rawVal.trim().match(/^\d+$/);
                                if (!numMatch) return;
                                var count = parseInt(numMatch[0], 10);
                                if (label.indexOf('message') >= 0 || label.indexOf('chat') >= 0) {
                                    if (lastMsgBadge >= 0 && count > lastMsgBadge) {
                                        forwardToNative('New Message', { body: 'You have ' + count + ' unread message(s).' }, 'message');
                                    }
                                    lastMsgBadge = count;
                                } else if (label.indexOf('friend') >= 0 || label.indexOf('request') >= 0) {
                                    if (lastFriendBadge >= 0 && count > lastFriendBadge) {
                                        forwardToNative('New Friend Request', { body: 'You have ' + count + ' friend request(s).' }, 'friend request');
                                    }
                                    lastFriendBadge = count;
                                    if (window.KothaHubAndroid && window.KothaHubAndroid.updateFriendBaseline) {
                                        window.KothaHubAndroid.updateFriendBaseline(count);
                                    }
                                } else if (label.indexOf('notif') >= 0 || label.indexOf('alert') >= 0) {
                                    if (lastNotifBadge >= 0 && count > lastNotifBadge) {
                                        forwardToNative('New Activity', { body: 'You have ' + count + ' new notification(s).' }, 'social');
                                    }
                                    lastNotifBadge = count;
                                    if (window.KothaHubAndroid) {
                                        window.KothaHubAndroid.updateUnreadBaseline(count);
                                    }
                                }
                            });
                            checkTitleCount();
                        }

                        scanBadges();

                        var scanScheduledTimer = null;
                        var observer = new MutationObserver(function(mutations) {
                            var isAuthPage = /\/reg\/|register|signup|login|signin|verify|otp|password|reset/i.test(window.location.href || '');
                            if (!isAuthPage) {
                                for (var mi = 0; mi < mutations.length; mi++) {
                                    var added = mutations[mi].addedNodes;
                                    for (var ai = 0; ai < added.length; ai++) {
                                        var node = added[ai];
                                        if (!node || node.nodeType !== 1) continue;
                                        var role = (node.getAttribute && (node.getAttribute('role') || '')).toLowerCase();
                                        var cls = (node.className && typeof node.className === 'string') ? node.className.toLowerCase() : '';
                                        if (role === 'alert' || role === 'status' || cls.indexOf('toast') >= 0 || cls.indexOf('notif-popup') >= 0 || cls.indexOf('snackbar') >= 0) {
                                            var txt = (node.innerText || node.textContent || '').trim();
                                            if (txt && txt.length >= 4 && txt.length <= 240) {
                                                forwardToNative('', { body: txt }, 'dom_alert');
                                            }
                                        }
                                    }
                                }
                            }
                            if (!scanScheduledTimer) {
                                scanScheduledTimer = setTimeout(function() {
                                    scanScheduledTimer = null;
                                    scanBadges();
                                }, 350);
                            }
                        });
                        if (document.body) {
                            observer.observe(document.body, { childList: true, subtree: true });
                        }
                        var titleEl = document.querySelector('title');
                        if (titleEl) {
                            new MutationObserver(checkTitleCount).observe(titleEl, { childList: true, characterData: true, subtree: true });
                        }
                    } catch (e) {}
                }, 2000);
            })();
        """.trimIndent()
    }
}
