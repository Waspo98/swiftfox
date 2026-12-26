package app.overbay.swiftfox.engine

import android.webkit.WebView
import androidx.webkit.JavaScriptExecutionWorld
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.overbay.swiftfox.data.db.UserscriptEntity
import app.overbay.swiftfox.data.db.ZappedRuleEntity
import app.overbay.swiftfox.features.adblock.CosmeticPayload
import app.overbay.swiftfox.features.darkreader.DarkReaderInjector
import app.overbay.swiftfox.features.darkreader.ResolvedWebDarkState
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.userscripts.UserscriptBridge
import app.overbay.swiftfox.features.userscripts.UserscriptRunAt
import app.overbay.swiftfox.features.zapper.ZapperController
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.util.Locale

data class GlobalPrepaintDarkConfig(
    val amoled: Boolean = false,
    val brightness: Int = 100,
    val contrast: Int = 100,
    val sepia: Int = 0,
    val skipNativeDark: Boolean = true,
    val globalEnabled: Boolean = false,
    val excludedHosts: Set<String> = emptySet(),
    val includedHosts: Set<String> = emptySet()
)

/**
 * Coordinates WebView script injection across `addDocumentStartJavaScript`, `onPageStarted`,
 * and `onPageFinished` for cosmetic rules, generic DOM cosmetic scanning, element zapper CSS,
 * Dark Reader, and syntax-isolated userscripts.
 */
object ScriptInjector {

    private val json = Json
    private val authorityFallbackRegex = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*)://([^/?#\\]+)""")

    fun extractOrigin(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull()
        if (uri != null && !uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank()) {
            val scheme = uri.scheme.lowercase(Locale.ROOT)
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host.lowercase(Locale.ROOT)
            val port = uri.port
            val isDefaultPort = (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
            return if (port > 0 && !isDefaultPort) "$scheme://$host:$port" else "$scheme://$host"
        }

        val m = authorityFallbackRegex.find(trimmed) ?: return null
        val scheme = m.groupValues[1].lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        val hostPort = m.groupValues[2].substringAfterLast('@')
        if (hostPort.isEmpty()) return null

        val host: String
        val port: Int
        if (hostPort.startsWith("[")) {
            val closeIdx = hostPort.indexOf(']')
            if (closeIdx <= 1) return null
            host = hostPort.substring(0, closeIdx + 1).lowercase(Locale.ROOT)
            val after = hostPort.substring(closeIdx + 1)
            port = if (after.startsWith(":")) after.substring(1).toIntOrNull() ?: -1 else -1
        } else {
            val colonIdx = hostPort.lastIndexOf(':')
            if (colonIdx > 0) {
                host = hostPort.substring(0, colonIdx).lowercase(Locale.ROOT)
                port = hostPort.substring(colonIdx + 1).toIntOrNull() ?: -1
            } else {
                host = hostPort.lowercase(Locale.ROOT)
                port = -1
            }
        }
        if (host.isBlank()) return null
        val isDefaultPort = (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
        return if (port in 1..65535 && !isDefaultPort) "$scheme://$host:$port" else "$scheme://$host"
    }

    fun buildCssStyleScript(styleId: String, css: String): String {
        val idLit = json.encodeToString(styleId)
        val cssLit = json.encodeToString(css)
        return """
            (function() {
                if (!location || (location.protocol !== 'http:' && location.protocol !== 'https:')) return;
                var id = $idLit;
                var css = $cssLit;
                function attach() {
                    var existing = document.getElementById(id);
                    if (!css) {
                        if (existing) existing.textContent = '';
                        return true;
                    }
                    if (!existing) {
                        var target = document.head || document.documentElement;
                        if (!target) return false;
                        existing = document.createElement('style');
                        existing.id = id;
                        existing.type = 'text/css';
                        target.appendChild(existing);
                    }
                    existing.textContent = css;
                    return true;
                }
                var done = false;
                var obs = null;
                function runOnce() {
                    if (done) return;
                    if (attach()) {
                        done = true;
                        if (obs) {
                            obs.disconnect();
                            obs = null;
                        }
                        document.removeEventListener('DOMContentLoaded', runOnce);
                    }
                }
                if (!attach()) {
                    if (typeof MutationObserver === 'function') {
                        obs = new MutationObserver(runOnce);
                        obs.observe(document, { childList: true, subtree: true });
                    }
                    document.addEventListener('DOMContentLoaded', runOnce, { once: true });
                }
            })();
        """.trimIndent()
    }

    fun buildCosmeticScriptletScript(
        injectedScript: String,
        guardKey: String = "__swiftfoxCosmeticScriptRan"
    ): String {
        if (injectedScript.isBlank()) return ""
        val guardLit = json.encodeToString(guardKey)
        return """
            (function() {
                if (Object.prototype.hasOwnProperty.call(window, $guardLit)) return;
                try {
                    Object.defineProperty(window, $guardLit, {
                        value: true,
                        writable: false,
                        configurable: false,
                        enumerable: false
                    });
                } catch (_d) {
                    window[$guardLit] = true;
                }
                try {
                    $injectedScript
                } catch (_e) {}
            })();
        """.trimIndent()
    }

    fun buildGenericCosmeticScanScript(bridgeToken: String): String {
        val tokenLit = json.encodeToString(bridgeToken)
        val schedKeyLit = json.encodeToString("__sfCosmScan_${bridgeToken.take(12)}")
        return """
            (function() {
                if (window !== window.top) return;
                if (!location || (location.protocol !== 'http:' && location.protocol !== 'https:')) return;
                var token = $tokenLit;
                var ch = window.SwiftfoxNativeChannel;
                if (!token || !ch || typeof ch.postMessage !== 'function') return;
                var postMsg = ch.postMessage.bind(ch);
                var seenClasses = Object.create(null);
                var seenIds = Object.create(null);
                var maxTokens = 1500;
                var classCount = 0;
                var idCount = 0;
                function scanAndReport() {
                    if (document.visibilityState === 'hidden') return;
                    if (idCount >= maxTokens && classCount >= maxTokens) return;
                    var newClasses = [];
                    var newIds = [];
                    var els = document.querySelectorAll('[class],[id]');
                    for (var i = 0; i < els.length; i++) {
                        if (idCount >= maxTokens && classCount >= maxTokens) break;
                        var el = els[i];
                        var id = el.id;
                        if (id && id.length <= 128 && !seenIds[id] && idCount < maxTokens) {
                            seenIds[id] = true;
                            idCount++;
                            newIds.push(id);
                        }
                        var cl = el.classList;
                        if (cl && cl.length > 0 && classCount < maxTokens) {
                            for (var j = 0; j < cl.length; j++) {
                                var cls = cl[j];
                                if (cls && cls.length <= 128 && !seenClasses[cls] && classCount < maxTokens) {
                                    seenClasses[cls] = true;
                                    classCount++;
                                    newClasses.push(cls);
                                    if (classCount >= maxTokens) break;
                                }
                            }
                        }
                    }
                    if (newClasses.length > 0 || newIds.length > 0) {
                        try {
                            postMsg(JSON.stringify({
                                channel: 'cosmetic',
                                token: token,
                                classesJson: JSON.stringify(newClasses),
                                idsJson: JSON.stringify(newIds)
                            }));
                        } catch (_e) {}
                    }
                }
                function scheduleIdleScan(timeoutMs) {
                    if (typeof window.requestIdleCallback === 'function') {
                        window.requestIdleCallback(scanAndReport, { timeout: timeoutMs });
                    } else {
                        setTimeout(scanAndReport, 0);
                    }
                }
                scheduleIdleScan(400);
                if (!Object.prototype.hasOwnProperty.call(window, $schedKeyLit)) {
                    try {
                        Object.defineProperty(window, $schedKeyLit, {
                            value: true,
                            writable: false,
                            configurable: false,
                            enumerable: false
                        });
                    } catch (_d) {
                        window[$schedKeyLit] = true;
                    }
                    setTimeout(function() { scheduleIdleScan(1000); }, 1500);
                }
            })();
        """.trimIndent()
    }

    fun buildPrepaintDarkCss(amoled: Boolean): String {
        val bg = if (amoled) "#000000" else "#181818"
        val fg = if (amoled) "#ffffff" else "#e8e8e8"
        return "html{background-color:$bg!important;color-scheme:dark!important;}" +
            "body,body :not(iframe):not(img):not(video):not(canvas):not(picture):not(svg){background-color:$bg!important;color:$fg!important;}"
    }

    /**
     * Builds a lightweight, token-free document-start script registered across `*` origins so
     * every brand-new navigation starts in the resolved dark surface before first paint while
     * honoring per-site light/dark overrides synchronously.
     */
    fun buildGlobalPrepaintDarkScript(config: GlobalPrepaintDarkConfig): String {
        val normalizedExcluded = config.excludedHosts
            .map { OmniboxEngine.normalizeHost(it) }
            .filter { it.isNotBlank() }
            .sorted()
        val normalizedIncluded = config.includedHosts
            .map { OmniboxEngine.normalizeHost(it) }
            .filter { it.isNotBlank() }
            .sorted()

        if (!config.globalEnabled && normalizedIncluded.isEmpty()) return ""

        val css = buildPrepaintDarkCss(amoled = config.amoled)

        val cssLit = json.encodeToString(css)
        val hostsLit = json.encodeToString(if (config.globalEnabled) normalizedExcluded else normalizedIncluded)
        val modeCheck = if (config.globalEnabled) {
            "if (list.indexOf(host) !== -1) return;"
        } else {
            "if (list.indexOf(host) === -1) return;"
        }
        val cleanupLogic = """
            var postDomTimer = function() { setTimeout(cleanup, 1500); };
            if (document.readyState === 'loading') {
                document.addEventListener('DOMContentLoaded', postDomTimer, { once: true });
            } else {
                postDomTimer();
            }
            setTimeout(cleanup, 6000);
        """.trimIndent()

        val excludedLit = json.encodeToString(normalizedExcluded)
        val includedLit = json.encodeToString(normalizedIncluded)
        val baseSubframeCfgJson = buildJsonObject {
            put("amoled", config.amoled)
            put("brightness", config.brightness.coerceIn(50, 150))
            put("contrast", config.contrast.coerceIn(50, 150))
            put("sepia", config.sepia.coerceIn(0, 100))
            put("skipNativeDark", config.skipNativeDark)
        }.toString()
        val globalEnabledLit = if (config.globalEnabled) "true" else "false"
        val subframeBranch = """
            if (window !== window.top) {
                var sfHost = '';
                var sfPath = '';
                try {
                    sfHost = (window.location && window.location.hostname || '').trim().toLowerCase().replace(/^\[|\]$/g, '').replace(/^www\./, '');
                    sfPath = (window.location && window.location.pathname || '').toLowerCase();
                } catch (e) {}
                if (sfHost && (
                    sfHost === 'challenges.cloudflare.com' ||
                    sfHost === 'hcaptcha.com' || sfHost.slice(-13) === '.hcaptcha.com' ||
                    sfHost === 'recaptcha.net' || sfHost.slice(-14) === '.recaptcha.net' ||
                    sfHost === 'arkoselabs.com' || sfHost.slice(-15) === '.arkoselabs.com' ||
                    sfHost === 'funcaptcha.com' || sfHost.slice(-15) === '.funcaptcha.com' ||
                    ((sfHost === 'google.com' || sfHost === 'gstatic.com') && sfPath.indexOf('/recaptcha') === 0) ||
                    sfHost === 'js.stripe.com' || sfHost === 'hooks.stripe.com' || sfHost === 'checkout.stripe.com' ||
                    sfHost === 'paypal.com' || sfHost.slice(-11) === '.paypal.com' ||
                    sfHost === 'braintreegateway.com' || sfHost.slice(-21) === '.braintreegateway.com' ||
                    sfHost === 'pay.google.com' || sfHost === 'applepay.cdn-apple.com'
                )) {
                    return;
                }
                var topHost = '';
                try {
                    if (window.location && window.location.ancestorOrigins && window.location.ancestorOrigins.length > 0) {
                        var topOrigin = window.location.ancestorOrigins[window.location.ancestorOrigins.length - 1];
                        if (topOrigin && topOrigin !== 'null') {
                            topHost = (new URL(topOrigin).hostname || '').trim().toLowerCase().replace(/^\[|\]$/g, '').replace(/^www\./, '');
                        }
                    }
                } catch (e) {}
                if (!topHost) {
                    try {
                        if (document.referrer) {
                            topHost = (new URL(document.referrer).hostname || '').trim().toLowerCase().replace(/^\[|\]$/g, '').replace(/^www\./, '');
                        }
                    } catch (e) {}
                }
                var sfExcluded = $excludedLit;
                var sfIncluded = $includedLit;
                var sfIsIncluded = !!(topHost && sfIncluded.indexOf(topHost) !== -1);
                var sfIsExcluded = !!(topHost && sfExcluded.indexOf(topHost) !== -1);
                var sfCfg = $baseSubframeCfgJson;
                sfCfg.enabled = $globalEnabledLit ? !sfIsExcluded : sfIsIncluded;
                sfCfg.forceOverride = sfIsIncluded;
                if (typeof window.__sfDarkSubframeBoot === 'function') {
                    window.__sfDarkSubframeBoot(sfCfg);
                } else {
                    try {
                        Object.defineProperty(window, '__sfDarkSubframePending', {
                            value: sfCfg,
                            writable: true,
                            enumerable: false,
                            configurable: true
                        });
                    } catch (e) {}
                }
                return;
            }
        """.trimIndent()

        return """
            (function() {
                $subframeBranch
                if (!location || (location.protocol !== 'http:' && location.protocol !== 'https:')) return;
                var host = (location.hostname || '').toLowerCase().replace(/^\[|\]$/g, '').replace(/^www\./, '');
                var list = $hostsLit;
                $modeCheck
                var id = 'swiftfox-prepaint-dark';
                var css = $cssLit;
                var attached = false;
                var cleaned = false;
                var obs = null;
                function attach() {
                    if (cleaned) return true;
                    var existing = document.getElementById(id);
                    if (!existing) {
                        var target = document.head || document.documentElement;
                        if (!target) return false;
                        existing = document.createElement('style');
                        existing.id = id;
                        existing.type = 'text/css';
                        target.appendChild(existing);
                    }
                    existing.textContent = css;
                    return true;
                }
                function cleanup() {
                    if (cleaned) return;
                    cleaned = true;
                    if (obs) {
                        obs.disconnect();
                        obs = null;
                    }
                    try {
                        var el = document.getElementById(id);
                        if (el && el.parentNode) el.parentNode.removeChild(el);
                    } catch (e) {}
                }
                function runOnce() {
                    if (attached || cleaned) return;
                    if (attach()) {
                        attached = true;
                        if (obs) {
                            obs.disconnect();
                            obs = null;
                        }
                        document.removeEventListener('DOMContentLoaded', runOnce);
                    }
                }
                if (!attach()) {
                    if (typeof MutationObserver === 'function') {
                        obs = new MutationObserver(runOnce);
                        obs.observe(document, { childList: true, subtree: true });
                    }
                    document.addEventListener('DOMContentLoaded', runOnce, { once: true });
                } else {
                    attached = true;
                }
                $cleanupLogic
            })();
        """.trimIndent()
    }

    fun registerGlobalPrepaintDarkScript(
        webView: WebView,
        previousHandler: ScriptHandler?,
        script: String,
        world: JavaScriptExecutionWorld? = null
    ): ScriptHandler? {
        runCatching { previousHandler?.remove() }
        return IsolatedWorldBridge.addDocumentStartScript(
            webView = webView,
            script = script,
            allowedOrigins = setOf("*"),
            world = world
        )
    }

    /**
     * Lightweight, 100% passive `document-start` DOM scroll & touch observer for main-frame
     * top-of-page (`scrollTop == 0`) pull-to-refresh. Announces `touchGateReady` on load,
     * `DOMContentLoaded`, and `pageshow` (bfcache restore), and reports (`channel: "touchGate"`)
     * whenever a touch starts inside a scrolled container (`scrollTop > 1`),
     * `overscroll-behavior-y: none`, a nested modal/sheet using `overscroll-behavior-y: contain`,
     * a restrictive `touch-action`, an active inner scroll, or a JS `preventDefault()` touch
     * handler — while allowing top-of-page pull at `scrollTop == 0` on full-viewport main
     * scrollers (such as Google Fi's `.SSPGKf`).
     */
    fun buildTouchScrollGateScript(): String = """
        (function() {
            if (window !== window.top) return;
            if (window.__sfTouchGateInstalled) return;
            window.__sfTouchGateInstalled = true;

            var touching = false;
            var blockedSentForTouch = false;
            var boundPostMessage = (function() {
                try {
                    var ch = window.${IsolatedWorldBridge.ISOLATED_CHANNEL_NAME} || window.SwiftfoxNativeChannel;
                    if (ch && typeof ch.postMessage === 'function') {
                        return ch.postMessage.bind(ch);
                    }
                } catch (_e) {}
                return null;
            })();

            function postChannel(payload) {
                try {
                    if (!boundPostMessage) {
                        var ch = window.${IsolatedWorldBridge.ISOLATED_CHANNEL_NAME} || window.SwiftfoxNativeChannel;
                        if (ch && typeof ch.postMessage === 'function') {
                            boundPostMessage = ch.postMessage.bind(ch);
                        }
                    }
                    if (boundPostMessage) {
                        boundPostMessage(JSON.stringify(payload));
                    }
                } catch (_e) {}
            }

            function postReady() {
                postChannel({ channel: 'touchGateReady' });
            }

            function postGate(blocked) {
                postChannel({
                    channel: 'touchGate',
                    blocked: !!blocked
                });
            }

            function onTouchBubble(e) {
                if (touching && !blockedSentForTouch && e.defaultPrevented) {
                    blockedSentForTouch = true;
                    postGate(true);
                }
            }

            var rootOverscrollBlockedCache = false;
            var rootOverscrollCachedAt = 0;

            function invalidateRootOverscrollCache() {
                rootOverscrollCachedAt = 0;
            }

            function attachWindowBubbleListeners() {
                invalidateRootOverscrollCache();
                window.removeEventListener('touchstart', onTouchBubble, false);
                window.removeEventListener('touchmove', onTouchBubble, false);
                window.addEventListener('touchstart', onTouchBubble, { passive: true });
                window.addEventListener('touchmove', onTouchBubble, { passive: true });
            }

            postReady();
            attachWindowBubbleListeners();
            document.addEventListener('DOMContentLoaded', function() {
                postReady();
                attachWindowBubbleListeners();
            }, { once: true, passive: true });
            window.addEventListener('load', attachWindowBubbleListeners, { once: true, passive: true });
            window.addEventListener('pageshow', postReady, { passive: true });

            function blocksVerticalPull(touchAction) {
                if (!touchAction || touchAction === 'auto' || touchAction === 'manipulation') {
                    return false;
                }
                var lower = touchAction.toLowerCase();
                if (lower.indexOf('pan-y') !== -1 || lower.indexOf('pan-down') !== -1) {
                    return false;
                }
                return true;
            }

            function inspectTarget(target) {
                try {
                    if (window.scrollY > 1) return true;
                    var se = document.scrollingElement;
                    if (se && se.scrollTop > 1) return true;

                    var viewportH = window.innerHeight ||
                        (document.documentElement ? document.documentElement.clientHeight : 0) ||
                        0;
                    var el = target && target.nodeType === 1
                        ? target
                        : (target && target.parentElement ? target.parentElement : null);
                    var steps = 0;
                    while (el && steps < 24) {
                        steps++;
                        var tag = el.tagName;
                        if (tag === 'CANVAS' || tag === 'IFRAME') {
                            return true;
                        }
                        if (tag === 'INPUT' && (el.type === 'range' || el.type === 'color')) {
                            return true;
                        }
                        var isVerticallyScrollable = el.scrollHeight > el.clientHeight + 1;
                        if (el.scrollTop > 1 && isVerticallyScrollable) {
                            var quickStyle = window.getComputedStyle ? window.getComputedStyle(el) : null;
                            if (quickStyle) {
                                var quickOvY = quickStyle.overflowY;
                                if (quickOvY === 'auto' || quickOvY === 'scroll' || quickOvY === 'overlay') {
                                    return true;
                                }
                            } else {
                                return true;
                            }
                        }
                        var skipComputedStyle = !isVerticallyScrollable &&
                            (tag === 'SPAN' || tag === 'A' || tag === 'STRONG' || tag === 'EM' ||
                             tag === 'B' || tag === 'I' || tag === 'IMG' || tag === 'SVG' ||
                             tag === 'PATH' || tag === 'P' || tag === 'LI' || tag === 'LABEL' ||
                             tag === 'TD' || tag === 'TH' || tag === 'H1' || tag === 'H2' ||
                             tag === 'H3' || tag === 'H4' || tag === 'H5' || tag === 'H6');
                        var style = (!skipComputedStyle && window.getComputedStyle) ? window.getComputedStyle(el) : null;
                        if (style) {
                            var obY = style.overscrollBehaviorY || style.overscrollBehavior || '';
                            if (obY === 'none') {
                                return true;
                            }
                            if (blocksVerticalPull(style.touchAction)) {
                                return true;
                            }
                            // Block pull-to-refresh on nested modals/sheets/textareas using
                            // overscroll-behavior-y: contain, while allowing top-of-page pull
                            // at scrollTop == 0 on full-viewport main scrollers (e.g. Google Fi).
                            if (obY === 'contain') {
                                var isFullViewportMainScroller =
                                    viewportH > 0 && el.clientHeight >= viewportH * 0.7;
                                if (!isFullViewportMainScroller) {
                                    return true;
                                }
                            }
                        }
                        var next = el.parentElement;
                        if (!next && el.getRootNode) {
                            var root = el.getRootNode();
                            if (root && root.host) {
                                next = root.host;
                            }
                        }
                        el = next;
                    }
                    var nowMs = Date.now();
                    if (nowMs - rootOverscrollCachedAt > 1000) {
                        var blockedRoot = false;
                        var rootNodes = [document.body, document.documentElement];
                        for (var ri = 0; ri < rootNodes.length; ri++) {
                            var rootNode = rootNodes[ri];
                            if (rootNode && window.getComputedStyle) {
                                var rootStyle = window.getComputedStyle(rootNode);
                                var rootObY = rootStyle.overscrollBehaviorY || rootStyle.overscrollBehavior || '';
                                if (rootObY === 'none') {
                                    blockedRoot = true;
                                    break;
                                }
                            }
                        }
                        rootOverscrollBlockedCache = blockedRoot;
                        rootOverscrollCachedAt = nowMs;
                    }
                    if (rootOverscrollBlockedCache) {
                        return true;
                    }
                } catch (_e) {}
                return false;
            }

            document.addEventListener('touchstart', function(e) {
                touching = true;
                var multiTouch = !!(e.touches && e.touches.length > 1);
                var blocked = multiTouch || inspectTarget(e.target);
                blockedSentForTouch = blocked;
                postGate(blocked);
            }, { capture: true, passive: true });

            document.addEventListener('scroll', function() {
                if (touching && !blockedSentForTouch) {
                    blockedSentForTouch = true;
                    postGate(true);
                }
            }, { capture: true, passive: true });

            var endTouch = function(e) {
                if (!e.touches || e.touches.length === 0) {
                    touching = false;
                    blockedSentForTouch = false;
                }
            };
            document.addEventListener('touchend', endTouch, { capture: true, passive: true });
            document.addEventListener('touchcancel', endTouch, { capture: true, passive: true });
        })();
    """.trimIndent()

    fun registerGlobalTouchScrollGateScript(
        webView: WebView,
        world: JavaScriptExecutionWorld? = null
    ): ScriptHandler? = IsolatedWorldBridge.addDocumentStartScript(
        webView = webView,
        script = buildTouchScrollGateScript(),
        allowedOrigins = setOf("*"),
        world = world
    )

    internal fun buildStandaloneDisplayModeShimScript(): String = """
        (function() {
          if (window !== window.top) return;
          if (window.__sfStandaloneShim) return;
          window.__sfStandaloneShim = true;
          try {
            if (typeof window.navigator.standalone === 'undefined') {
              Object.defineProperty(window.navigator, 'standalone', {
                get: function() { return true; },
                configurable: true
              });
            }
          } catch (_e) {}
          try {
            var origMatchMedia = window.matchMedia;
            if (typeof origMatchMedia === 'function') {
              window.matchMedia = function(query) {
                var q = String(query || '').toLowerCase().replace(/\s+/g, '');
                var isStandaloneExact = q === '(display-mode:standalone)' ||
                  q === 'alland(display-mode:standalone)' ||
                  q === 'screenand(display-mode:standalone)';
                if (isStandaloneExact) {
                  return {
                    matches: true,
                    media: query,
                    onchange: null,
                    addListener: function() {},
                    removeListener: function() {},
                    addEventListener: function() {},
                    removeEventListener: function() {},
                    dispatchEvent: function() { return false; }
                  };
                }
                var isBrowserExact = q === '(display-mode:browser)' ||
                  q === 'alland(display-mode:browser)' ||
                  q === 'screenand(display-mode:browser)';
                if (isBrowserExact) {
                  return {
                    matches: false,
                    media: query,
                    onchange: null,
                    addListener: function() {},
                    removeListener: function() {},
                    addEventListener: function() {},
                    removeEventListener: function() {},
                    dispatchEvent: function() { return false; }
                  };
                }
                return origMatchMedia.call(window, query);
              };
            }
          } catch (_e) {}
        })();
    """.trimIndent()

    fun registerStandaloneDisplayModeShim(webView: WebView): ScriptHandler? {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return null
        return runCatching {
            WebViewCompat.addDocumentStartJavaScript(webView, buildStandaloneDisplayModeShimScript(), setOf("*"))
        }.getOrNull()
    }

    /**
     * Ensures standalone PWAs report the device's CSS width (`width=device-width`) rather than
     * falling back to Chromium's 980px desktop virtual viewport when pages omit or hardcode a
     * wider viewport tag. Existing `width=device-width` directives (e.g. `viewport-fit=cover`)
     * are preserved untouched.
     */
    fun buildEnsureMobileViewportScript(): String = """
        (function() {
          if (window !== window.top) return;
          if (!location || (location.protocol !== 'http:' && location.protocol !== 'https:')) return;
          if (window.__sfMobileVp) return;
          window.__sfMobileVp = true;

          function normalizeMeta(meta) {
            var raw = meta.getAttribute('content') || '';
            var parts = raw.split(',');
            var kept = [];
            var hasValidWidth = false;
            var scaleAdjusted = false;
            for (var i = 0; i < parts.length; i++) {
              var item = parts[i].trim();
              if (!item) continue;
              var eq = item.indexOf('=');
              if (eq <= 0) {
                kept.push(item);
                continue;
              }
              var key = item.slice(0, eq).trim().toLowerCase();
              var value = item.slice(eq + 1).trim();
              if (key === 'width') {
                if (value.toLowerCase() === 'device-width') {
                  hasValidWidth = true;
                }
                continue;
              }
              if (key === 'initial-scale') {
                var scale = parseFloat(value);
                if (!isFinite(scale) || scale < 1) {
                  scaleAdjusted = true;
                  kept.push('initial-scale=1');
                } else {
                  kept.push(item);
                }
                continue;
              }
              kept.push(item);
            }
            if (hasValidWidth && !scaleAdjusted) return;
            var next = ['width=device-width'];
            var hasScale = false;
            for (var j = 0; j < kept.length; j++) {
              if (/^initial-scale\s*=/i.test(kept[j])) hasScale = true;
              next.push(kept[j]);
            }
            if (!hasScale) next.push('initial-scale=1');
            var joined = next.join(', ');
            if (joined !== raw) {
              meta.setAttribute('content', joined);
            }
          }

          function ensure(insertIfMissing) {
            var metas = document.querySelectorAll('meta[name="viewport" i]');
            if (metas.length > 0) {
              for (var i = 0; i < metas.length; i++) {
                normalizeMeta(metas[i]);
              }
              return true;
            }
            if (!insertIfMissing) return false;
            var target = document.head || document.documentElement;
            if (!target) return false;
            var el = document.createElement('meta');
            el.setAttribute('name', 'viewport');
            el.setAttribute('content', 'width=device-width, initial-scale=1');
            if (target.firstChild) target.insertBefore(el, target.firstChild);
            else target.appendChild(el);
            return true;
          }

          ensure(false);
          var vpObs = null;
          function stopObserver() {
            if (vpObs) {
              try { vpObs.disconnect(); } catch (e) {}
              vpObs = null;
            }
          }
          if (typeof MutationObserver === 'function') {
            var headTarget = document.head || document.documentElement;
            if (headTarget) {
              vpObs = new MutationObserver(function() {
                ensure(false);
              });
              vpObs.observe(headTarget, {
                childList: true,
                subtree: true,
                attributes: true,
                attributeFilter: ['content', 'name']
              });
            }
          }
          if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', function() { ensure(true); }, { once: true });
          } else {
            ensure(true);
          }
          if (document.readyState === 'complete') {
            stopObserver();
          } else {
            window.addEventListener('load', stopObserver, { once: true });
            setTimeout(stopObserver, 4000);
          }
        })();
    """.trimIndent()

    fun registerGlobalMobileViewportScript(
        webView: WebView,
        world: JavaScriptExecutionWorld? = null
    ): ScriptHandler? = IsolatedWorldBridge.addDocumentStartScript(
        webView = webView,
        script = buildEnsureMobileViewportScript(),
        allowedOrigins = setOf("*"),
        world = world
    )

    /**
     * Reports a wide CSS layout viewport (`width=targetWidthPx`, default `1120`) in Desktop mode
     * so responsive websites switch cleanly to desktop layouts on unfolded/tablet screens without
     * needing to spoof a Linux desktop OS. Preserves non-conflicting directives like `viewport-fit=cover`.
     */
    fun buildEnsureWideViewportScript(targetWidthPx: Int = 1120): String = """
        (function() {
          if (window !== window.top) return;
          if (!location || (location.protocol !== 'http:' && location.protocol !== 'https:')) return;
          if (window.__sfWideVp) return;
          window.__sfWideVp = true;
          var targetWidth = 'width=$targetWidthPx';

          function normalizeMeta(meta) {
            var raw = meta.getAttribute('content') || '';
            var parts = raw.split(',');
            var kept = [];
            var hasTargetWidth = false;
            var strippedScale = false;
            for (var i = 0; i < parts.length; i++) {
              var item = parts[i].trim();
              if (!item) continue;
              var eq = item.indexOf('=');
              if (eq <= 0) {
                kept.push(item);
                continue;
              }
              var key = item.slice(0, eq).trim().toLowerCase();
              var value = item.slice(eq + 1).trim();
              if (key === 'width') {
                if (value === '$targetWidthPx') {
                  hasTargetWidth = true;
                }
                continue;
              }
              if (key === 'initial-scale' || key === 'minimum-scale' || key === 'maximum-scale' || key === 'user-scalable') {
                strippedScale = true;
                continue;
              }
              kept.push(item);
            }
            if (hasTargetWidth && !strippedScale) return;
            var next = [targetWidth].concat(kept);
            var joined = next.join(', ');
            if (joined !== raw) {
              meta.setAttribute('content', joined);
            }
          }

          function ensure(insertIfMissing) {
            var metas = document.querySelectorAll('meta[name="viewport" i]');
            if (metas.length > 0) {
              for (var i = 0; i < metas.length; i++) {
                normalizeMeta(metas[i]);
              }
              return true;
            }
            if (!insertIfMissing) return false;
            var target = document.head || document.documentElement;
            if (!target) return false;
            var el = document.createElement('meta');
            el.setAttribute('name', 'viewport');
            el.setAttribute('content', targetWidth);
            if (target.firstChild) target.insertBefore(el, target.firstChild);
            else target.appendChild(el);
            return true;
          }

          ensure(false);
          var vpObs = null;
          function stopObserver() {
            if (vpObs) {
              try { vpObs.disconnect(); } catch (e) {}
              vpObs = null;
            }
          }
          if (typeof MutationObserver === 'function') {
            var headTarget = document.head || document.documentElement;
            if (headTarget) {
              vpObs = new MutationObserver(function() {
                ensure(false);
              });
              vpObs.observe(headTarget, {
                childList: true,
                subtree: true,
                attributes: true,
                attributeFilter: ['content', 'name']
              });
            }
          }
          if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', function() { ensure(true); }, { once: true });
          } else {
            ensure(true);
          }
          if (document.readyState === 'complete') {
            stopObserver();
          } else {
            window.addEventListener('load', stopObserver, { once: true });
            setTimeout(stopObserver, 4000);
          }
        })();
    """.trimIndent()

    fun registerGlobalWideViewportScript(
        webView: WebView,
        targetWidthPx: Int = 1120,
        world: JavaScriptExecutionWorld? = null
    ): ScriptHandler? = IsolatedWorldBridge.addDocumentStartScript(
        webView = webView,
        script = buildEnsureWideViewportScript(targetWidthPx),
        allowedOrigins = setOf("*"),
        world = world
    )

    fun registerDocumentStartScripts(
        webView: WebView,
        previousHandlers: List<ScriptHandler>,
        origin: String,
        cosmeticCss: String,
        cosmeticScriptletJs: String = "",
        cosmeticKey: String = "",
        zappedCss: String,
        gmShimInitJs: String,
        documentStartUserscriptSnippets: List<String>
    ): List<ScriptHandler> {
        previousHandlers.forEach { runCatching { it.remove() } }
        if (origin.isBlank() || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return emptyList()
        }

        val originLit = json.encodeToString(origin)
        val allowedOrigins = setOf(origin)
        val handlers = mutableListOf<ScriptHandler>()

        fun registerGuarded(rawJs: String) {
            if (rawJs.isBlank()) return
            val wrapped = buildString(rawJs.length + 180) {
                append("(function(){\n")
                append("if (window !== window.top) return;\n")
                append("if (!window.location || window.location.origin !== ").append(originLit).append(") return;\n")
                append(rawJs)
                append("\n})();")
            }
            runCatching {
                WebViewCompat.addDocumentStartJavaScript(webView, wrapped, allowedOrigins)
            }.getOrNull()?.let { handlers.add(it) }
        }

        val cssBlock = buildString {
            if (cosmeticCss.isNotBlank()) {
                append(buildCssStyleScript("swiftfox-cosmetic", cosmeticCss)).append('\n')
            }
            if (zappedCss.isNotBlank()) {
                append(buildCssStyleScript("swiftfox-zapped", zappedCss)).append('\n')
            }
        }
        if (cssBlock.isNotBlank()) {
            registerGuarded(cssBlock)
        }
        if (cosmeticScriptletJs.isNotBlank()) {
            val scriptletBlock = if (cosmeticKey.isNotBlank()) {
                buildCosmeticScriptletScript(cosmeticScriptletJs, cosmeticKey)
            } else {
                cosmeticScriptletJs
            }
            registerGuarded(scriptletBlock)
        }

        if (documentStartUserscriptSnippets.isNotEmpty()) {
            if (gmShimInitJs.isNotBlank()) {
                registerGuarded(gmShimInitJs)
            }
            // Register each userscript separately so a syntax error in one never blocks siblings
            documentStartUserscriptSnippets.forEach { snippet ->
                registerGuarded(snippet)
            }
        }

        return handlers
    }

    internal fun wrapMainFrameOnly(rawJs: String): String {
        if (rawJs.isBlank()) return ""
        return buildString(rawJs.length + 64) {
            append("(function(){\n")
            append("if (window !== window.top) return;\n")
            append(rawJs)
            append("\n})();")
        }
    }

    /**
     * Proactively registers enabled `@run-at document-start` userscripts across `*` origins
     * (guarded to top-level frames and each script's compiled URL matcher) so they execute at
     * true document-start even on the very first visit to an origin.
     */
    fun registerProactiveDocumentStartUserscripts(
        webView: WebView,
        previousHandlers: List<ScriptHandler>,
        gmShimInitJs: String,
        documentStartSnippets: List<String>
    ): List<ScriptHandler> {
        previousHandlers.forEach { runCatching { it.remove() } }
        if ((gmShimInitJs.isBlank() && documentStartSnippets.isEmpty()) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        ) {
            return emptyList()
        }
        val handlers = mutableListOf<ScriptHandler>()
        val guardedShim = wrapMainFrameOnly(gmShimInitJs)
        if (guardedShim.isNotBlank()) {
            runCatching {
                WebViewCompat.addDocumentStartJavaScript(webView, guardedShim, setOf("*"))
            }.getOrNull()?.let { handlers.add(it) }
        }
        documentStartSnippets.forEach { snippet ->
            val guardedSnippet = wrapMainFrameOnly(snippet)
            if (guardedSnippet.isNotBlank()) {
                runCatching {
                    WebViewCompat.addDocumentStartJavaScript(webView, guardedSnippet, setOf("*"))
                }.getOrNull()?.let { handlers.add(it) }
            }
        }
        return handlers
    }

    fun buildAppendGenericCosmeticCssScript(css: String): String {
        val cssLit = json.encodeToString(css)
        return """
            (function(){
              try {
                var css = $cssLit;
                if (!css) return;
                var id = 'swiftfox-cosmetic-generic';
                var el = document.getElementById(id);
                if (!el) {
                  el = document.createElement('style');
                  el.id = id;
                  el.type = 'text/css';
                  (document.head || document.documentElement).appendChild(el);
                }
                if (el.textContent.indexOf(css) === -1) {
                  el.textContent += '\n' + css;
                }
              } catch (e) {}
            })();
        """.trimIndent()
    }

    /**
     * Wraps [script] so it only runs when `window.location.origin === expectedOrigin`,
     * preventing rotated bridge tokens from leaking into a departing origin during navigation.
     */
    fun wrapOriginGuardedScript(expectedOrigin: String, script: String): String {
        if (expectedOrigin.isBlank() || script.isBlank()) return ""
        val originLit = json.encodeToString(expectedOrigin)
        return buildString(script.length + originLit.length + 96) {
            append("(function(){\n")
            append("if (!window.location || window.location.origin !== ").append(originLit).append(") return;\n")
            append(script)
            append("\n})();")
        }
    }

    /**
     * Immediately injects Dark Reader on the Main thread during `onPageStarted` without waiting for
     * Adblock/Room I/O or a redundant fast-probe round-trip. Guarded to [expectedOrigin] so an
     * early evaluation can never leak tokens into a departing origin.
     */
    fun injectDarkReaderOnPageStarted(
        webView: WebView,
        expectedOrigin: String,
        tokens: BridgeTokenSet,
        darkState: ResolvedWebDarkState,
        darkReaderInjector: DarkReaderInjector,
        isDestroyed: () -> Boolean = { false }
    ) {
        if (isDestroyed() || expectedOrigin.isBlank()) return
        if (!darkState.enabled) {
            webView.evaluateJavascript(darkReaderInjector.buildDisableScript(tokens.darkReaderKey), null)
            return
        }
        val guarded = darkReaderInjector.buildApplyScript(
            state = darkState,
            bridgeToken = tokens.darkReaderToken,
            runtimeKey = tokens.darkReaderKey,
            expectedOrigin = expectedOrigin
        )
        if (guarded.isNotEmpty()) {
            webView.evaluateJavascript(guarded, null)
        }
    }

    fun injectDarkReaderFastOrFull(
        webView: WebView,
        tokens: BridgeTokenSet,
        darkState: ResolvedWebDarkState,
        darkReaderInjector: DarkReaderInjector,
        isDestroyed: () -> Boolean = { false }
    ) {
        if (isDestroyed()) return
        if (!darkState.enabled) {
            webView.evaluateJavascript(darkReaderInjector.buildDisableScript(tokens.darkReaderKey), null)
            return
        }
        val originAtCall = extractOrigin(webView.url.orEmpty()) ?: return
        val fastScript = darkReaderInjector.buildFastApplyScript(darkState, tokens.darkReaderKey)
        webView.evaluateJavascript(fastScript) { result ->
            if (isDestroyed()) return@evaluateJavascript
            if (result?.trim() == "\"ok\"") return@evaluateJavascript
            if (extractOrigin(webView.url.orEmpty()) != originAtCall) return@evaluateJavascript
            val applyFull = {
                val guarded = darkReaderInjector.buildApplyScript(
                    state = darkState,
                    bridgeToken = tokens.darkReaderToken,
                    runtimeKey = tokens.darkReaderKey,
                    expectedOrigin = originAtCall
                )
                if (guarded.isNotEmpty()) {
                    webView.evaluateJavascript(guarded, null)
                }
            }
            if (darkState.skipNativeDark && !darkState.isSiteOverride) {
                webView.evaluateJavascript(darkReaderInjector.buildNativeDarkProbeScript(tokens.darkReaderToken)) { probe ->
                    if (isDestroyed()) return@evaluateJavascript
                    if (probe?.trim() == "\"native\"") {
                        return@evaluateJavascript
                    }
                    if (extractOrigin(webView.url.orEmpty()) == originAtCall) {
                        applyFull()
                    }
                }
            } else {
                applyFull()
            }
        }
    }

    fun injectOnPageStarted(
        webView: WebView,
        tokens: BridgeTokenSet,
        cosmetic: CosmeticPayload,
        zappedRules: List<ZappedRuleEntity>,
        zapperController: ZapperController,
        docStartUserscripts: List<Pair<UserscriptEntity, Map<String, String>>>,
        userscriptBridge: UserscriptBridge,
        skipIfClaimedRuntime: Pair<String, String>? = null,
        gmTokenOverride: String? = null,
        gmKeyOverride: String? = null,
        isDestroyed: () -> Boolean = { false }
    ) {
        if (isDestroyed()) return
        if (cosmetic.css.isNotBlank()) {
            webView.evaluateJavascript(buildCssStyleScript("swiftfox-cosmetic", cosmetic.css), null)
        }
        if (cosmetic.injectedScript.isNotBlank()) {
            webView.evaluateJavascript(
                buildCosmeticScriptletScript(cosmetic.injectedScript, tokens.cosmeticKey),
                null
            )
        }
        if (zappedRules.isNotEmpty()) {
            webView.evaluateJavascript(zapperController.buildApplyZappedCssScript(zappedRules), null)
        }

        if (docStartUserscripts.isNotEmpty()) {
            val effectiveGmToken = gmTokenOverride?.takeIf { it.isNotBlank() } ?: tokens.gmToken
            val effectiveGmKey = gmKeyOverride?.takeIf { it.isNotBlank() } ?: tokens.gmKey
            val shimJs = userscriptBridge.buildShimInitScript(effectiveGmToken, effectiveGmKey)
            if (shimJs.isNotBlank()) {
                webView.evaluateJavascript(shimJs, null)
            }
            userscriptBridge.buildPerScriptSnippets(
                scriptsWithStorage = docStartUserscripts,
                runAt = UserscriptRunAt.DOCUMENT_START,
                bridgeToken = effectiveGmToken,
                runtimeKey = effectiveGmKey,
                skipIfClaimedRuntime = skipIfClaimedRuntime?.takeIf { it.first != effectiveGmKey }
            ).forEach { snippet ->
                webView.evaluateJavascript(snippet, null)
            }
        }
    }

    fun injectOnPageFinished(
        webView: WebView,
        tokens: BridgeTokenSet,
        cosmetic: CosmeticPayload,
        runGenericCosmeticScan: Boolean,
        zappedRules: List<ZappedRuleEntity>,
        zapperController: ZapperController,
        docEndUserscripts: List<Pair<UserscriptEntity, Map<String, String>>>,
        docIdleUserscripts: List<Pair<UserscriptEntity, Map<String, String>>>,
        userscriptBridge: UserscriptBridge,
        gmTokenOverride: String? = null,
        gmKeyOverride: String? = null,
        isDestroyed: () -> Boolean = { false }
    ) {
        if (isDestroyed()) return
        if (cosmetic.css.isNotBlank()) {
            webView.evaluateJavascript(buildCssStyleScript("swiftfox-cosmetic", cosmetic.css), null)
        }
        if (cosmetic.injectedScript.isNotBlank()) {
            webView.evaluateJavascript(
                buildCosmeticScriptletScript(cosmetic.injectedScript, tokens.cosmeticKey),
                null
            )
        }
        if (runGenericCosmeticScan && !cosmetic.generichide) {
            webView.evaluateJavascript(buildGenericCosmeticScanScript(tokens.cosmeticToken), null)
        }
        if (zappedRules.isNotEmpty()) {
            webView.evaluateJavascript(zapperController.buildApplyZappedCssScript(zappedRules), null)
        }

        val hasAnyUserscripts = docEndUserscripts.isNotEmpty() || docIdleUserscripts.isNotEmpty()
        val effectiveGmToken = gmTokenOverride?.takeIf { it.isNotBlank() } ?: tokens.gmToken
        val effectiveGmKey = gmKeyOverride?.takeIf { it.isNotBlank() } ?: tokens.gmKey
        if (hasAnyUserscripts) {
            val shimJs = userscriptBridge.buildShimInitScript(effectiveGmToken, effectiveGmKey)
            if (shimJs.isNotBlank()) {
                webView.evaluateJavascript(shimJs, null)
            }
        }
        if (docEndUserscripts.isNotEmpty()) {
            userscriptBridge.buildPerScriptSnippets(
                scriptsWithStorage = docEndUserscripts,
                runAt = UserscriptRunAt.DOCUMENT_END,
                bridgeToken = effectiveGmToken,
                runtimeKey = effectiveGmKey
            ).forEach { snippet ->
                webView.evaluateJavascript(snippet, null)
            }
        }
        if (docIdleUserscripts.isNotEmpty()) {
            userscriptBridge.buildPerScriptSnippets(
                scriptsWithStorage = docIdleUserscripts,
                runAt = UserscriptRunAt.DOCUMENT_IDLE,
                bridgeToken = effectiveGmToken,
                runtimeKey = effectiveGmKey
            ).forEach { snippet ->
                webView.evaluateJavascript(snippet, null)
            }
        }
    }
}
