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

    /**
     * Metadata for a URL that is already on the list. Lets the page report a
     * response's size/filename even when it never reads the body, without
     * creating a row for every non-media request.
     */
    @JavascriptInterface
    fun onMediaMetadataOnly(token: String, url: String, contentLength: Long, fileName: String) {
        if (!tokenValidator(token) || url.isBlank()) return
        if (contentLength <= 0 && fileName.isBlank()) return
        onMediaMetadata(url, contentLength, fileName)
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
                    var objectToString = Object.prototype.toString;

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

                    function resolveUrl(rawUrl) {
                        if (!rawUrl || typeof rawUrl !== 'string') return '';
                        if (rawUrl.startsWith('data:') || rawUrl.startsWith('blob:')) return '';
                        try {
                            if (!rawUrl.startsWith('http://') && !rawUrl.startsWith('https://') && !rawUrl.startsWith('//')) {
                                return new URL(rawUrl, window.location.href).href;
                            }
                            if (rawUrl.startsWith('//')) return window.location.protocol + rawUrl;
                        } catch(e) {}
                        return rawUrl;
                    }

                    function notifyMedia(rawUrl, mimeType, headersObj, contentLength, fileName) {
                        var resolvedUrl = resolveUrl(rawUrl);
                        if (!resolvedUrl) return;
                        try {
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

                    // A direct media file, including the audio formats that are
                    // otherwise only familiar by extension.
                    var MEDIA_FILE_REGEX = /\.(m3u8|mpd|mp4|webm|mkv|m4v|mov|flv|avi|3gp|mp3|m4a|aac|flac|ogg|wav|opus)([?#]|$)/i;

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
                               MEDIA_FILE_REGEX.test(lower) ||
                               lower.indexOf('/hls/') !== -1 ||
                               lower.indexOf('/dash/') !== -1 ||
                               lower.indexOf('videoplayback') !== -1 ||
                               (lower.indexOf('format=') !== -1 && (lower.indexOf('m3u8') !== -1 || lower.indexOf('mp4') !== -1));
                    }

                    // The scan loop re-reads the same DOM on every mutation; one
                    // bridge call per URL per document is enough.
                    var domReported = {};
                    var domReportedCount = 0;
                    function notifyDomMedia(rawUrl, mimeType, requireCandidate) {
                        var resolved = resolveUrl(rawUrl);
                        if (!resolved || domReported[resolved]) return;
                        if (requireCandidate && !isMediaCandidateUrl(resolved)) return;
                        if (domReportedCount >= 500) { domReported = {}; domReportedCount = 0; }
                        domReported[resolved] = true;
                        domReportedCount++;
                        notifyMedia(resolved, mimeType || '');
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
                                notifyDomMedia(src, el.type || '', false);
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
                                    notifyDomMedia(iframeSrc, 'text/html', false);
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
                                    if (resName && isMediaCandidateUrl(resName)) notifyDomMedia(resName, '', false);
                                }
                            }
                        } catch(e) {}
                    }

                    // Direct links and social-player metadata: files that never
                    // play inside <video> (download links, og:video embeds) would
                    // otherwise stay invisible. Anchors must end in a media
                    // extension — "master"/"playlist" words appear in nav links.
                    var LINK_SCAN_SELECTOR = 'a[href], link[rel~="preload"][href], meta[property="og:video"],' +
                        ' meta[property="og:video:url"], meta[property="og:video:secure_url"],' +
                        ' meta[property="og:audio"], meta[name="twitter:player:stream"]';

                    function scanDocumentLinks() {
                        try {
                            var nodes = document.querySelectorAll(LINK_SCAN_SELECTOR);
                            var limit = Math.min(nodes.length, 500);
                            for (var i = 0; i < limit; i++) {
                                var el = nodes[i];
                                var raw = el.tagName === 'META' ? el.content : el.href;
                                if (!raw) continue;
                                if (el.tagName === 'A' && !MEDIA_FILE_REGEX.test(raw)) continue;
                                notifyDomMedia(raw, el.type || '', true);
                            }
                        } catch(e) {}
                    }

                    // 1. Intercept HTMLMediaElement property setters & lifecycle methods
                    try {
                        var origPlay = HTMLMediaElement.prototype.play;
                        HTMLMediaElement.prototype.play = function() {
                            if (this.src) notifyDomMedia(this.src, this.type || '', false);
                            if (this.currentSrc) notifyDomMedia(this.currentSrc, this.type || '', false);
                            return origPlay.apply(this, arguments);
                        };

                        var origLoad = HTMLMediaElement.prototype.load;
                        HTMLMediaElement.prototype.load = function() {
                            if (this.src) notifyDomMedia(this.src, this.type || '', false);
                            if (this.currentSrc) notifyDomMedia(this.currentSrc, this.type || '', false);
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
                                    if (val) notifyDomMedia(val, this.type || '', false);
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
                                    if (val) notifyDomMedia(val, this.type || '', false);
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

                            var streamUrlRegex = /https?:\/\/[^\s"'<>\\]+\.(m3u8|mpd|mp4|webm|mkv|m4v|mov|flv|mp3|m4a|aac|flac|ogg|wav|opus)(\?[^\s"'<>]*)?/gi;
                            var match;
                            while ((match = streamUrlRegex.exec(text)) !== null) {
                                if (match[0]) notifyMedia(match[0], '', headersObj);
                            }
                        } catch(e) {}
                    }

                    // `Content-Range: bytes 0-1023/1234567` is the only place a
                    // ranged response states the whole size; a plain length is the
                    // fallback.
                    function totalLength(getHeader) {
                        try {
                            var range = getHeader('content-range') || '';
                            var total = parseInt(range.substring(range.lastIndexOf('/') + 1), 10);
                            if (!isNaN(total) && total > 0) return total;
                            var length = parseInt(getHeader('content-length') || '-1', 10);
                            return isNaN(length) ? -1 : length;
                        } catch(e) { return -1; }
                    }

                    function headerTotalLength(headers) {
                        return totalLength(function(name) {
                            return headers && headers.get ? headers.get(name) : null;
                        });
                    }

                    // Shared by fetch and XHR: the filename a Content-Disposition value carries.
                    function dispositionFileName(value) {
                        try {
                            value = value || '';
                            var star = /filename\*\s*=\s*UTF-8''([^;]+)/i.exec(value);
                            if (star && star[1]) return decodeURIComponent(star[1]);
                            var plain = /filename\s*=\s*"?([^";]+)"?/i.exec(value);
                            return plain && plain[1] ? plain[1] : '';
                        } catch(e) { return ''; }
                    }

                    function headerFileName(headers) {
                        try {
                            return dispositionFileName(headers && headers.get ? headers.get('content-disposition') : '');
                        } catch(e) { return ''; }
                    }

                    function isMediaContentType(cType) {
                        var t = (cType || '').toLowerCase();
                        return t.indexOf('video') !== -1 || t.indexOf('audio') !== -1 ||
                               t.indexOf('mpegurl') !== -1 || t.indexOf('dash') !== -1 ||
                               t.indexOf('ogg') !== -1;
                    }

                    function isTextContentType(cType) {
                        var t = (cType || '').toLowerCase();
                        return t.indexOf('text/') === 0 || t.indexOf('json') !== -1 || t.indexOf('xml') !== -1 ||
                               t.indexOf('javascript') !== -1 || t.indexOf('mpegurl') !== -1;
                    }

                    // Pages often read a body as an ArrayBuffer (hls.js does for playlists).
                    // A manifest served as application/octet-stream is still plain text, so
                    // peek at the first bytes instead of trusting the content type.
                    function textFromBuffer(buf, cType) {
                        try {
                            if (!buf || typeof TextDecoder !== 'function') return '';
                            if (!(buf.byteLength > 0) || buf.byteLength > 2000000) return '';
                            if (!isTextContentType(cType)) {
                                var head = new TextDecoder().decode(new Uint8Array(buf, 0, Math.min(buf.byteLength, 64)));
                                if (head.indexOf('#EXTM3U') === -1 && head.indexOf('<MPD') === -1 && head.indexOf('<?xml') === -1) return '';
                            }
                            return new TextDecoder().decode(buf);
                        } catch(e) { return ''; }
                    }

                    // 2. Intercept fetch API for request and response body sniffing.
                    //    The response is observed, not cloned: a clone makes the browser read and
                    //    buffer every body, including ones the page never looks at. Wrapping the
                    //    body readers scans the bodies the page reads anyway, for free.
                    var observedResponses = typeof WeakSet === 'function' ? new WeakSet() : null;

                    function wrapBodyReader(response, name, onResult) {
                        var orig = response[name];
                        if (typeof orig !== 'function') return;
                        response[name] = function() {
                            var result = orig.apply(this, arguments);
                            try {
                                // Side branch only: the page still gets the original promise.
                                result.then(function(value) { try { onResult(value); } catch(e) {} }, function() {});
                            } catch(e) {}
                            return result;
                        };
                    }

                    function headersToObject(headers) {
                        var result = {};
                        if (!headers) return result;
                        try {
                            if (typeof headers.forEach === 'function') {
                                headers.forEach(function(value, key) { result[key] = value; });
                            } else if (typeof headers.length === 'number') {
                                for (var i = 0; i < headers.length; i++) {
                                    if (headers[i]) result[headers[i][0]] = String(headers[i][1]);
                                }
                            } else {
                                for (var key in headers) {
                                    if (Object.prototype.hasOwnProperty.call(headers, key)) {
                                        result[key] = String(headers[key]);
                                    }
                                }
                            }
                        } catch(e) {}
                        return result;
                    }

                    function observeFetchResponse(response, reqUrl, reqHeaders) {
                        if (!response || typeof response !== 'object') return;
                        if (observedResponses) {
                            if (observedResponses.has(response)) return;
                            observedResponses.add(response);
                        }
                        var baseUrl = response.url || reqUrl;
                        var cType = (response.headers && response.headers.get && response.headers.get('content-type')) || '';
                        var length = headerTotalLength(response.headers);
                        var fileName = headerFileName(response.headers);

                        // After a redirect the row was created under the request URL;
                        // report the URL that actually answered.
                        if (baseUrl !== reqUrl && isMediaCandidateUrl(baseUrl)) {
                            notifyMedia(baseUrl, cType, reqHeaders, length, fileName);
                            return;
                        }
                        if (isMediaContentType(cType)) {
                            notifyMedia(baseUrl, cType, reqHeaders, length, fileName);
                            return;
                        }
                        // Pages often hand media to the native pipeline without ever
                        // reading the body; headers alone still upgrade a listed row.
                        var bodyRead = false;
                        var metadataReported = false;
                        function reportMetadata() {
                            if (metadataReported || !(length > 0 || fileName)) return;
                            metadataReported = true;
                            var metadataUrl = resolveUrl(baseUrl);
                            if (metadataUrl) {
                                call('onMediaMetadataOnly', SNIFFER_TOKEN, metadataUrl, length, fileName);
                            }
                        }
                        // A body this large is media or a download, never an API reply.
                        // Its size is still worth reporting; only content scanning is skipped.
                        if (length > 2000000) {
                            reportMetadata();
                            return;
                        }
                        function markRead() {
                            bodyRead = true;
                            reportMetadata();
                        }
                        wrapBodyReader(response, 'text', function(text) {
                            markRead();
                            sniffResponseContent(text, baseUrl, reqHeaders);
                        });
                        wrapBodyReader(response, 'json', function(value) {
                            markRead();
                            sniffResponseContent(JSON.stringify(value), baseUrl, reqHeaders);
                        });
                        wrapBodyReader(response, 'arrayBuffer', function(buf) {
                            markRead();
                            sniffResponseContent(textFromBuffer(buf, cType), baseUrl, reqHeaders);
                        });
                        setTimeout(function() {
                            if (!bodyRead) reportMetadata();
                        }, 0);

                        var origClone = response.clone;
                        if (typeof origClone === 'function') {
                            response.clone = function() {
                                var copy = origClone.apply(this, arguments);
                                try { observeFetchResponse(copy, reqUrl, reqHeaders); } catch(e) {}
                                return copy;
                            };
                        }
                    }

                    var origFetch = window.fetch;
                    if (origFetch) {
                        window.fetch = function(input, init) {
                            var isRequest = false;
                            try { isRequest = objectToString.call(input) === '[object Request]'; } catch(e) {}
                            var reqUrl = isRequest ? input.url : (typeof input === 'string' ? input : (input && input.url ? input.url : ''));
                            // A Request object carries its own headers; init.headers wins.
                            var reqHeaders = headersToObject((init && init.headers) || (isRequest ? input.headers : null));
                            if (reqUrl && isMediaCandidateUrl(reqUrl)) {
                                notifyMedia(reqUrl, '', reqHeaders);
                            }

                            return origFetch.apply(this, arguments).then(function(response) {
                                try { observeFetchResponse(response, reqUrl, reqHeaders); } catch(e) {}
                                return response;
                            });
                        };
                    }

                    // 3. Intercept XMLHttpRequest for request and response body sniffing
                    var origOpen = XMLHttpRequest.prototype.open;
                    var origSetHeader = XMLHttpRequest.prototype.setRequestHeader;
                    XMLHttpRequest.prototype.open = function(method, url) {
                        this.__hzUrl = url;
                        this.__hzUrlReported = false;
                        this.__hzHeaders = {};
                        return origOpen.apply(this, arguments);
                    };
                    XMLHttpRequest.prototype.setRequestHeader = function(header, value) {
                        if (!this.__hzHeaders) this.__hzHeaders = {};
                        this.__hzHeaders[header] = value;
                        return origSetHeader.apply(this, arguments);
                    };

                    // Body text of a finished XHR. responseText throws unless responseType is
                    // '' or 'text', so every other type is read through `response`.
                    function xhrBodyText(xhr, cType) {
                        try {
                            var type = xhr.responseType || '';
                            if (type === '' || type === 'text') return xhr.responseText || '';
                            if (type === 'json') return JSON.stringify(xhr.response) || '';
                            if (type === 'arraybuffer') return textFromBuffer(xhr.response, cType);
                        } catch(e) {}
                        return '';
                    }

                    function xhrTotalLength(xhr) {
                        return totalLength(function(name) { return xhr.getResponseHeader(name); });
                    }

                    function handleXhrLoad(xhr) {
                        try {
                            var headersObj = xhr.__hzHeaders || {};
                            var cType = xhr.getResponseHeader('content-type') || '';
                            var finalUrl = xhr.responseURL || xhr.__hzUrl;
                            var length = xhrTotalLength(xhr);
                            var fileName = dispositionFileName(xhr.getResponseHeader('content-disposition'));
                            // Metadata must land on the row that exists. That row was
                            // created under the request URL, which differs after a redirect.
                            var reportUrl = resolveUrl(xhr.__hzUrlReported ? xhr.__hzUrl : finalUrl);
                            if (isMediaContentType(cType) || (finalUrl !== xhr.__hzUrl && isMediaCandidateUrl(finalUrl))) {
                                notifyMedia(reportUrl, cType, headersObj, length, fileName);
                            } else if (length > 0 || fileName) {
                                call('onMediaMetadataOnly', SNIFFER_TOKEN, reportUrl, length, fileName);
                            }
                            var body = xhrBodyText(xhr, cType);
                            if (body) sniffResponseContent(body, reportUrl, headersObj);
                        } catch(e) {}
                    }

                    var origSend = XMLHttpRequest.prototype.send;
                    XMLHttpRequest.prototype.send = function() {
                        var xhr = this;
                        if (typeof xhr.__hzUrl === 'string' && isMediaCandidateUrl(xhr.__hzUrl)) {
                            xhr.__hzUrlReported = true;
                            notifyMedia(xhr.__hzUrl, '', xhr.__hzHeaders || {});
                        }
                        // One listener per XHR object, however often it is reused; it reads the URL
                        // stored by the latest open(). Wrapping onreadystatechange here chained a
                        // new wrapper on every send and lost to pages that set their handler later.
                        if (!xhr.__hzListening) {
                            xhr.__hzListening = true;
                            try { xhr.addEventListener('load', function() { handleXhrLoad(xhr); }, false); } catch(e) {}
                        }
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
                        scanDocumentLinks();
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
                    scanDocumentLinks();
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
