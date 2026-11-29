package com.rhnxdev.hzplayer.browser.media

import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.util.Log

/**
 * JS bridge for the injected media sniffer. Every call must carry the
 * per-document token that only the injected script knows — the interface itself
 * is reachable from all frames, including cross-origin iframes.
 */
class MediaSnifferBridge(
    private val tokenValidator: (String) -> Boolean,
    private val onMediaDetected: (url: String, title: String, mimeType: String, headers: Map<String, String>) -> Unit,
    /** Response metadata reported alongside a URL (size, server filename). */
    private val onMediaMetadata: (url: String, contentLength: Long, fileName: String) -> Unit = { _, _, _ -> },
    /** A `blob:` source with known size/type — used to fill in MSE players. */
    private val onBlobMedia: (blobUrl: String, size: Long, mimeType: String) -> Unit = { _, _, _ -> },
    private val onPlaybackStateChanged: (isPlaying: Boolean) -> Unit = {},
    private val onPipRequested: () -> Unit = {},
) {
    @JavascriptInterface
    fun onMediaFound(token: String, url: String, title: String, mimeType: String) {
        if (!tokenValidator(token) || url.isBlank()) return
        onMediaDetected(url, title, mimeType, emptyMap())
    }

    /** Called from JS whenever a page <video> starts/stops playing. */
    @JavascriptInterface
    fun onVideoPlaybackChanged(token: String, isPlaying: Boolean) {
        if (!tokenValidator(token)) return
        onPlaybackStateChanged(isPlaying)
    }

    /** Called from JS when the page invokes the web Picture-in-Picture API. */
    @JavascriptInterface
    fun onEnterPipRequested(token: String) {
        if (!tokenValidator(token)) return
        onPipRequested()
    }

    @JavascriptInterface
    fun onMediaFoundWithHeaders(token: String, url: String, title: String, mimeType: String, headersJson: String) {
        if (!tokenValidator(token) || url.isBlank()) return
        onMediaDetected(url, title, mimeType, parseHeadersJson(headersJson))
    }

    /**
     * URL + headers + the response facts a URL alone cannot give: exact byte
     * length and the server's filename (Content-Disposition).
     */
    @JavascriptInterface
    fun onMediaFoundDetailed(
        token: String,
        url: String,
        title: String,
        mimeType: String,
        headersJson: String,
        contentLength: Long,
        fileName: String,
    ) {
        if (!tokenValidator(token) || url.isBlank()) return
        onMediaDetected(url, title, mimeType, parseHeadersJson(headersJson))
        if (contentLength > 0 || fileName.isNotBlank()) {
            onMediaMetadata(url, contentLength, fileName)
        }
    }

    @JavascriptInterface
    fun onBlobMediaCreated(token: String, blobUrl: String, size: Long, mimeType: String) {
        if (!tokenValidator(token) || blobUrl.isBlank() || size <= 0) return
        onBlobMedia(blobUrl, size, mimeType)
    }

    private fun parseHeadersJson(json: String): Map<String, String> {
        if (json.isBlank()) return emptyMap()
        val result = mutableMapOf<String, String>()
        try {
            val obj = org.json.JSONObject(json)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.optString(key)
                if (key.isNotBlank() && value.isNotBlank()) {
                    result[key] = value
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse JS headers JSON: ${e.message}")
        }
        return result
    }

    companion object {
        private const val TAG = "MediaSnifferBridge"
        const val INTERFACE_NAME = "HzMediaSniffer"
        private const val TOKEN_PLACEHOLDER = "__HZ_SNIFFER_TOKEN__"

        // Built once and reused — rebuilding the script (interpolation +
        // trimIndent) on every page load is wasteful.
        private val SNIFFER_JS: String by lazy {
            """
                (function() {
                    if (window.__hzMediaSnifferInjected) return;
                    window.__hzMediaSnifferInjected = true;

                    // Closure-scoped per-document secret, substituted at injection
                    // time. The bridge rejects calls without it, so frames that
                    // never received this script can't drive the sniffer.
                    var SNIFFER_TOKEN = __HZ_SNIFFER_TOKEN__;

                    // Resolved per call: the interface is added before the page
                    // loads, but a script injected into a restored document must
                    // still find it.
                    function iface() {
                        try { return window.${INTERFACE_NAME} || null; } catch(e) { return null; }
                    }

                    function call(name) {
                        try {
                            var api = iface();
                            if (api && typeof api[name] === 'function') {
                                return api[name].apply(api, Array.prototype.slice.call(arguments, 1));
                            }
                        } catch(e) {}
                    }

                    function notifyMedia(rawUrl, mimeType, headersObj, contentLength, fileName) {
                        if (!rawUrl || typeof rawUrl !== 'string') return;
                        if (rawUrl.startsWith('data:')) return;
                        try {
                            var resolvedUrl = rawUrl;
                            if (!rawUrl.startsWith('http://') && !rawUrl.startsWith('https://') && !rawUrl.startsWith('//')) {
                                resolvedUrl = new URL(rawUrl, window.location.href).href;
                            } else if (rawUrl.startsWith('//')) {
                                resolvedUrl = window.location.protocol + rawUrl;
                            }
                            if (resolvedUrl.startsWith('blob:')) return;
                            var headersJson = headersObj ? JSON.stringify(headersObj) : '';
                            var api = iface();
                            if (api && typeof api.onMediaFoundDetailed === 'function' &&
                                ((contentLength && contentLength > 0) || fileName)) {
                                call('onMediaFoundDetailed', SNIFFER_TOKEN, resolvedUrl, document.title || '', mimeType || '',
                                     headersJson, contentLength > 0 ? contentLength : -1, fileName || '');
                            } else if (api && typeof api.onMediaFoundWithHeaders === 'function') {
                                call('onMediaFoundWithHeaders', SNIFFER_TOKEN, resolvedUrl, document.title || '', mimeType || '', headersJson);
                            } else {
                                call('onMediaFound', SNIFFER_TOKEN, resolvedUrl, document.title || '', mimeType || '');
                            }
                        } catch(e) {}
                    }

                    function isMediaCandidateUrl(url) {
                        if (!url || typeof url !== 'string') return false;
                        var lower = url.toLowerCase();

                        // Disguised HLS playlists and master streams
                        var isDisguisedHls = lower.indexOf('cl-master') !== -1 || lower.indexOf('master') !== -1 ||
                                             lower.indexOf('playlist') !== -1 || lower.indexOf('manifest') !== -1 ||
                                             lower.indexOf('index-f') !== -1 || lower.indexOf('stream-f') !== -1 ||
                                             lower.indexOf('vnd.apple.mpegurl') !== -1;

                        // Discard static non-media assets UNLESS matching a master stream pattern
                        if (!isDisguisedHls && (lower.indexOf('.woff') !== -1 || lower.indexOf('.woff2') !== -1 ||
                            lower.indexOf('.css') !== -1 || lower.indexOf('.png') !== -1 || lower.indexOf('.jpg') !== -1 || lower.indexOf('.ttf') !== -1)) {
                            return false;
                        }
                        if (lower.indexOf('.js') !== -1 && !isDisguisedHls) return false;

                        return isDisguisedHls ||
                               lower.indexOf('.m3u8') !== -1 ||
                               lower.indexOf('.mpd') !== -1 ||
                               lower.indexOf('.mp4') !== -1 ||
                               lower.indexOf('.webm') !== -1 ||
                               lower.indexOf('.mkv') !== -1 ||
                               lower.indexOf('/hls/') !== -1 ||
                               lower.indexOf('/dash/') !== -1 ||
                               lower.indexOf('videoplayback') !== -1 ||
                               (lower.indexOf('format=') !== -1 && (lower.indexOf('m3u8') !== -1 || lower.indexOf('mp4') !== -1));
                    }

                    // Blob/MSE players never expose a URL the downloader can use,
                    // but the Blob itself carries the real size and MIME type.
                    var blobMeta = {};
                    var reportedBlobs = {};
                    var blobCount = 0;
                    try {
                        var origCreateObjectURL = URL.createObjectURL;
                        if (origCreateObjectURL) {
                            URL.createObjectURL = function(obj) {
                                var blobUrl = origCreateObjectURL.apply(URL, arguments);
                                try {
                                    var size = (obj && typeof obj.size === 'number') ? obj.size : -1;
                                    var type = (obj && obj.type) ? String(obj.type) : '';
                                    var name = (obj && obj.name) ? String(obj.name) : '';
                                    if (size >= 0) {
                                        blobMeta[blobUrl] = { size: size, type: type, name: name };
                                        blobCount++;
                                        if (blobCount > 32) {
                                            var first = Object.keys(blobMeta)[0];
                                            if (first) { delete blobMeta[first]; blobCount--; }
                                        }
                                    }
                                } catch(e) {}
                                return blobUrl;
                            };
                        }
                    } catch(e) {}

                    function reportBlob(blobUrl) {
                        try {
                            if (!blobUrl || !blobUrl.startsWith('blob:') || reportedBlobs[blobUrl]) return;
                            var meta = blobMeta[blobUrl];
                            if (!meta || !(meta.size > 0)) return;
                            reportedBlobs[blobUrl] = true;
                            call('onBlobMediaCreated', SNIFFER_TOKEN, blobUrl, meta.size, meta.type || '');
                        } catch(e) {}
                    }

                    // Open shadow roots hide the <video> from document.querySelectorAll.
                    var shadowRoots = [];
                    var lastShadowScan = 0;
                    function collectShadowRoots() {
                        try {
                            var now = Date.now();
                            // Walking every element is expensive; mutations fire in
                            // bursts, so one pass every two seconds is enough.
                            if (now - lastShadowScan < 2000) return;
                            lastShadowScan = now;
                            var roots = [];
                            var all = document.querySelectorAll('*');
                            var limit = Math.min(all.length, 3000);
                            for (var i = 0; i < limit; i++) {
                                var root = all[i].shadowRoot;
                                if (root) {
                                    roots.push(root);
                                    var inner = root.querySelectorAll('*');
                                    var innerLimit = Math.min(inner.length, 500);
                                    for (var j = 0; j < innerLimit; j++) {
                                        if (inner[j].shadowRoot) roots.push(inner[j].shadowRoot);
                                    }
                                }
                            }
                            shadowRoots = roots;
                        } catch(e) {}
                    }

                    function scanRoot(root) {
                        try {
                            var elements = root.querySelectorAll('video, audio, source');
                            for (var i = 0; i < elements.length; i++) {
                                var el = elements[i];
                                var src = el.src || el.currentSrc;
                                if (!src) continue;
                                if (src.startsWith('blob:')) { reportBlob(src); continue; }
                                notifyMedia(src, el.type || '');
                            }
                        } catch(e) {}
                    }

                    function scanMediaElements() {
                        scanRoot(document);
                        for (var r = 0; r < shadowRoots.length; r++) scanRoot(shadowRoots[r]);

                        try {
                            var iframes = document.querySelectorAll('iframe');
                            for (var k = 0; k < iframes.length; k++) {
                                var iframe = iframes[k];
                                var iframeSrc = iframe.src;
                                if (iframeSrc && iframeSrc.indexOf('about:blank') === -1 && isMediaCandidateUrl(iframeSrc)) {
                                    notifyMedia(iframeSrc, 'text/html');
                                }
                                try {
                                    if (iframe.contentDocument) scanRoot(iframe.contentDocument);
                                } catch(err) {}
                            }
                        } catch(e) {}

                        scanPerformanceResources();
                    }

                    function scanPerformanceResources() {
                        try {
                            if (window.performance && typeof window.performance.getEntriesByType === 'function') {
                                var resources = window.performance.getEntriesByType('resource');
                                for (var r = 0; r < resources.length; r++) {
                                    var resName = resources[r].name;
                                    if (resName && isMediaCandidateUrl(resName)) notifyMedia(resName, '');
                                }
                            }
                        } catch(e) {}
                    }

                    // 1. Intercept HTMLMediaElement property setters & lifecycle methods
                    try {
                        var origPlay = HTMLMediaElement.prototype.play;
                        HTMLMediaElement.prototype.play = function() {
                            if (this.src) notifyMedia(this.src, this.type || '');
                            if (this.currentSrc) notifyMedia(this.currentSrc, this.type || '');
                            return origPlay.apply(this, arguments);
                        };

                        var origLoad = HTMLMediaElement.prototype.load;
                        HTMLMediaElement.prototype.load = function() {
                            if (this.src) notifyMedia(this.src, this.type || '');
                            if (this.currentSrc) notifyMedia(this.currentSrc, this.type || '');
                            return origLoad.apply(this, arguments);
                        };
                    } catch(e) {}

                    try {
                        var mediaSrcProp = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
                        if (mediaSrcProp && mediaSrcProp.set) {
                            var origMediaSrcSet = mediaSrcProp.set;
                            Object.defineProperty(HTMLMediaElement.prototype, 'src', {
                                get: mediaSrcProp.get,
                                set: function(val) {
                                    if (val) notifyMedia(val, this.type || '');
                                    return origMediaSrcSet.call(this, val);
                                },
                                configurable: true,
                                enumerable: true
                            });
                        }
                    } catch(e) {}

                    try {
                        var sourceSrcProp = Object.getOwnPropertyDescriptor(HTMLSourceElement.prototype, 'src');
                        if (sourceSrcProp && sourceSrcProp.set) {
                            var origSourceSrcSet = sourceSrcProp.set;
                            Object.defineProperty(HTMLSourceElement.prototype, 'src', {
                                get: sourceSrcProp.get,
                                set: function(val) {
                                    if (val) notifyMedia(val, this.type || '');
                                    return origSourceSrcSet.call(this, val);
                                },
                                configurable: true,
                                enumerable: true
                            });
                        }
                    } catch(e) {}

                    // Helper to scan text/JSON response bodies for embedded stream URLs
                    function sniffResponseContent(text, baseUrl, headersObj) {
                        if (!text || typeof text !== 'string') return;
                        // Cloning and regex-scanning a large payload stalls the page.
                        if (text.length > 2000000) return;
                        try {
                            if (text.indexOf('#EXTM3U') !== -1 || text.indexOf('#EXT-X-STREAM-INF') !== -1 || text.indexOf('<MPD') !== -1) {
                                notifyMedia(baseUrl, text.indexOf('<MPD') !== -1 ? 'application/dash+xml' : 'application/x-mpegURL', headersObj);
                            }

                            var streamUrlRegex = /https?:\/\/[^\s"'<>\\]+\.(m3u8|mpd|mp4|webm|mkv)(\?[^\s"'<>]*)?/gi;
                            var match;
                            while ((match = streamUrlRegex.exec(text)) !== null) {
                                if (match[0]) notifyMedia(match[0], '', headersObj);
                            }
                        } catch(e) {}
                    }

                    function headerLength(headers) {
                        try {
                            var value = headers && headers.get ? headers.get('content-length') : null;
                            var parsed = parseInt(value, 10);
                            return isNaN(parsed) ? -1 : parsed;
                        } catch(e) { return -1; }
                    }

                    function headerFileName(headers) {
                        try {
                            var value = (headers && headers.get ? headers.get('content-disposition') : '') || '';
                            var star = /filename\*\s*=\s*UTF-8''([^;]+)/i.exec(value);
                            if (star && star[1]) return decodeURIComponent(star[1]);
                            var plain = /filename\s*=\s*"?([^";]+)"?/i.exec(value);
                            return plain && plain[1] ? plain[1] : '';
                        } catch(e) { return ''; }
                    }

                    // 2. Intercept fetch API for request and response body sniffing
                    var origFetch = window.fetch;
                    if (origFetch) {
                        window.fetch = function() {
                            var url = arguments[0];
                            var options = arguments[1] || {};
                            var reqUrl = (typeof url === 'string') ? url : (url && url.url ? url.url : '');
                            var reqHeaders = {};
                            if (options.headers) {
                                if (typeof options.headers.forEach === 'function') {
                                    options.headers.forEach(function(v, k) { reqHeaders[k] = v; });
                                } else if (typeof options.headers === 'object') {
                                    reqHeaders = options.headers;
                                }
                            }
                            if (reqUrl && isMediaCandidateUrl(reqUrl)) {
                                notifyMedia(reqUrl, '', reqHeaders);
                            }

                            return origFetch.apply(this, arguments).then(function(response) {
                                try {
                                    if (response && response.clone) {
                                        var cType = (response.headers && response.headers.get('content-type')) || '';
                                        var length = headerLength(response.headers);
                                        var fileName = headerFileName(response.headers);
                                        if (cType.indexOf('video') !== -1 || cType.indexOf('mpegurl') !== -1 || cType.indexOf('dash') !== -1) {
                                            notifyMedia(response.url || reqUrl, cType, reqHeaders, length, fileName);
                                        } else if (length < 0 || length <= 2000000) {
                                            response.clone().text().then(function(text) {
                                                sniffResponseContent(text, response.url || reqUrl, reqHeaders);
                                            }).catch(function(){});
                                        }
                                    }
                                } catch(e) {}
                                return response;
                            });
                        };
                    }

                    // 3. Intercept XMLHttpRequest for request and response body sniffing
                    var origOpen = XMLHttpRequest.prototype.open;
                    var origSetHeader = XMLHttpRequest.prototype.setRequestHeader;
                    XMLHttpRequest.prototype.open = function(method, url) {
                        this.__hzUrl = url;
                        this.__hzHeaders = {};
                        return origOpen.apply(this, arguments);
                    };
                    XMLHttpRequest.prototype.setRequestHeader = function(header, value) {
                        if (!this.__hzHeaders) this.__hzHeaders = {};
                        this.__hzHeaders[header] = value;
                        return origSetHeader.apply(this, arguments);
                    };

                    var origSend = XMLHttpRequest.prototype.send;
                    XMLHttpRequest.prototype.send = function() {
                        var xhr = this;
                        if (typeof xhr.__hzUrl === 'string' && isMediaCandidateUrl(xhr.__hzUrl)) {
                            notifyMedia(xhr.__hzUrl, '', xhr.__hzHeaders || {});
                        }
                        try {
                            var origOnReady = xhr.onreadystatechange;
                            xhr.onreadystatechange = function() {
                                if (xhr.readyState === 4) {
                                    try {
                                        var cType = xhr.getResponseHeader('content-type') || '';
                                        var length = parseInt(xhr.getResponseHeader('content-length') || '-1', 10);
                                        var disposition = xhr.getResponseHeader('content-disposition') || '';
                                        var fileName = '';
                                        var star = /filename\*\s*=\s*UTF-8''([^;]+)/i.exec(disposition);
                                        if (star && star[1]) { try { fileName = decodeURIComponent(star[1]); } catch(e) {} }
                                        else {
                                            var plain = /filename\s*=\s*"?([^";]+)"?/i.exec(disposition);
                                            if (plain && plain[1]) fileName = plain[1];
                                        }
                                        if (cType.indexOf('video') !== -1 || cType.indexOf('mpegurl') !== -1 || cType.indexOf('dash') !== -1) {
                                            notifyMedia(xhr.__hzUrl, cType, xhr.__hzHeaders || {}, length, fileName);
                                        }
                                        if (xhr.responseText) {
                                            sniffResponseContent(xhr.responseText, xhr.__hzUrl, xhr.__hzHeaders || {});
                                        }
                                    } catch(e) {}
                                }
                                if (origOnReady) return origOnReady.apply(this, arguments);
                            };
                        } catch(e) {}
                        return origSend.apply(this, arguments);
                    };

                    // 4. Hook URL.createObjectURL for MediaSource/Blob streams
                    try {
                        var origCreate = URL.createObjectURL;
                        if (origCreate) {
                            URL.createObjectURL = function(obj) {
                                var blobUrl = origCreate.apply(this, arguments);
                                setTimeout(function() { scanMediaElements(); }, 0);
                                return blobUrl;
                            };
                        }
                    } catch(e) {}

                    // 5. Anti-Popunder & Transparent Overlay Suppressor
                    function cleanupPopunderOverlays() {
                        try {
                            var elements = document.querySelectorAll('div, iframe');
                            for (var i = 0; i < elements.length; i++) {
                                var el = elements[i];
                                if (el.tagName === 'VIDEO' || el.querySelector('video')) continue;
                                var style = window.getComputedStyle(el);
                                if (style.position === 'fixed' || style.position === 'absolute') {
                                    var opacity = parseFloat(style.opacity);
                                    var w = el.offsetWidth || 0;
                                    var h = el.offsetHeight || 0;
                                    var isFullScreen = (w >= window.innerWidth * 0.8 && h >= window.innerHeight * 0.8);
                                    // Only strip near-invisible click-catchers (popunder traps).
                                    // Visible fullscreen overlays with high z-index are legit UI
                                    // (site captchas, cookie banners, login modals) — removing
                                    // them made custom captchas vanish right after a click.
                                    if (isFullScreen && opacity <= 0.05) {
                                        if (el.parentNode) el.parentNode.removeChild(el);
                                    }
                                }
                            }
                        } catch(e) {}
                    }

                    document.addEventListener('click', function() {
                        setTimeout(cleanupPopunderOverlays, 100);
                        setTimeout(scanMediaElements, 300);
                    }, true);
                    setInterval(function() {
                        cleanupPopunderOverlays();
                        scanMediaElements();
                    }, 1500);

                    // 6. Video playback state tracking + web PiP API bridge.
                    //    WebView doesn't implement requestPictureInPicture(), so site
                    //    PiP buttons silently no-op — polyfill it to enter native PiP.
                    var hzPlayingVideos = 0;
                    function notifyPlayback() {
                        call('onVideoPlaybackChanged', SNIFFER_TOKEN, hzPlayingVideos > 0);
                    }
                    function recountPlayingVideos() {
                        try {
                            var count = 0;
                            var vids = document.querySelectorAll('video');
                            for (var i = 0; i < vids.length; i++) {
                                var v = vids[i];
                                if (!v.paused && !v.ended && v.readyState > 2) count++;
                            }
                            hzPlayingVideos = count;
                            notifyPlayback();
                        } catch(e) {}
                    }
                    document.addEventListener('play', recountPlayingVideos, true);
                    document.addEventListener('playing', recountPlayingVideos, true);
                    document.addEventListener('pause', recountPlayingVideos, true);
                    document.addEventListener('ended', recountPlayingVideos, true);
                    document.addEventListener('emptied', recountPlayingVideos, true);
                    setInterval(recountPlayingVideos, 2000);
                    recountPlayingVideos();

                    try {
                        HTMLVideoElement.prototype.requestPictureInPicture = function() {
                            var vid = this;
                            // Fullscreen the video first (routes into onShowCustomView)
                            // so the native PiP window shows only the video, not the page
                            try {
                                if (vid.requestFullscreen) {
                                    var p = vid.requestFullscreen();
                                    if (p && p.catch) p.catch(function(){});
                                } else if (vid.webkitRequestFullscreen) {
                                    vid.webkitRequestFullscreen();
                                }
                            } catch(e) {}
                            call('onEnterPipRequested', SNIFFER_TOKEN);
                            return Promise.resolve({});
                        };
                        Object.defineProperty(document, 'pictureInPictureEnabled', {
                            get: function() { return true; },
                            configurable: true
                        });
                        Object.defineProperty(HTMLVideoElement.prototype, 'disablePictureInPicture', {
                            get: function() { return false; },
                            set: function(v) {},
                            configurable: true
                        });
                    } catch(e) {}

                    // Initial scan & dynamic mutation observer & media event listeners
                    collectShadowRoots();
                    scanMediaElements();
                    cleanupPopunderOverlays();
                    var observer = new MutationObserver(function() {
                        collectShadowRoots();
                        scanMediaElements();
                        cleanupPopunderOverlays();
                    });
                    if (document.body) {
                        observer.observe(document.body, { childList: true, subtree: true });
                    } else {
                        document.addEventListener('DOMContentLoaded', function() {
                            if (document.body) observer.observe(document.body, { childList: true, subtree: true });
                        });
                    }
                })();
            """.trimIndent()
        }

        /** Last token→script substitution; a navigation injects up to four times with the same token. */
        @Volatile private var lastInjected: Pair<String, String>? = null

        /**
         * Injects DOM media listeners for HTML5 video/audio elements, fetch, and XMLHttpRequest.
         * The script is self-guarded, so repeat calls within one document are no-ops.
         */
        fun injectSnifferJs(webView: WebView, token: String) {
            if (token.isBlank()) return
            val script = lastInjected?.takeIf { it.first == token }?.second
                ?: SNIFFER_JS.replace(TOKEN_PLACEHOLDER, org.json.JSONObject.quote(token))
                    .also { lastInjected = token to it }
            webView.post {
                webView.evaluateJavascript(script, null)
            }
        }
    }
}
