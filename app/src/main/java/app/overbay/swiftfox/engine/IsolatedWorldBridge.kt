package app.overbay.swiftfox.engine

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.JavaScriptExecutionWorld
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Manages an isolated [JavaScriptExecutionWorld] (`"swiftfox_isolated"`) and dedicated
 * [WebViewCompat.WebMessageListener] (`SwiftfoxIsolatedChannel`) for browser-internal DOM scripts
 * (touchScrollGate, viewport normalization, prepaint dark, subframe Dark Reader stub, media
 * observer, and DOM favicon link extraction).
 *
 * Falls back transparently to the page world + `SwiftfoxNativeChannel` on older WebView builds
 * where `JS_INJECTION_IN_FRAME_AND_WORLD` is not supported.
 */
internal object IsolatedWorldBridge {

    const val ISOLATED_WORLD_NAME = "swiftfox_isolated"
    const val ISOLATED_CHANNEL_NAME = "SwiftfoxIsolatedChannel"

    fun isIsolatedWorldSupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)

    fun createWorldOrNull(webView: WebView): JavaScriptExecutionWorld? {
        if (!isIsolatedWorldSupported()) return null
        return runCatching {
            WebViewCompat.getExecutionWorld(webView, ISOLATED_WORLD_NAME)
        }.getOrNull()
    }

    fun registerIsolatedMessageListener(
        webView: WebView,
        world: JavaScriptExecutionWorld?,
        onMessage: (raw: String, sourceOrigin: Uri, isMainFrame: Boolean, replyProxy: JavaScriptReplyProxy) -> Unit
    ): Boolean {
        if (world == null || !isIsolatedWorldSupported()) return false
        return runCatching {
            WebViewCompat.addWebMessageListener(
                webView,
                ISOLATED_CHANNEL_NAME,
                setOf("*"),
                world
            ) { _, message, sourceOrigin, isMainFrame, replyProxy ->
                val raw = message.data ?: return@addWebMessageListener
                onMessage(raw, sourceOrigin, isMainFrame, replyProxy)
            }
            true
        }.getOrDefault(false)
    }

    fun removeIsolatedMessageListener(webView: WebView, world: JavaScriptExecutionWorld?) {
        if (world == null || !isIsolatedWorldSupported()) return
        runCatching {
            WebViewCompat.removeWebMessageListener(webView, world, ISOLATED_CHANNEL_NAME)
        }
    }

    fun addDocumentStartScript(
        webView: WebView,
        script: String,
        allowedOrigins: Set<String> = setOf("*"),
        world: JavaScriptExecutionWorld? = null
    ): ScriptHandler? {
        if (script.isBlank()) return null
        if (world != null && isIsolatedWorldSupported()) {
            val added = runCatching {
                WebViewCompat.addJavaScriptOnEvent(
                    webView,
                    script,
                    WebViewCompat.INJECTION_EVENT_DOCUMENT_START,
                    allowedOrigins,
                    world
                )
            }.getOrNull()
            if (added != null) return added
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return null
        }
        return runCatching {
            WebViewCompat.addDocumentStartJavaScript(webView, script, allowedOrigins)
        }.getOrNull()
    }

    /**
     * Lightweight ~3 KB subframe Dark Reader bootstrap registered at `DOCUMENT_START` in the
     * isolated world. Runs `isDenylistedSubframe()` FIRST (CAPTCHAs, payment iframes, video embeds)
     * before touching anything or requesting the 118 KB Dark Reader runtime lazily over the bridge.
     */
    fun buildSubframeDarkStubScript(): String = """
        (function() {
          if (window === window.top) return;
          if (window.__sfSubframeStubInstalled) return;
          window.__sfSubframeStubInstalled = true;

          var href = '';
          var protocol = '';
          var host = '';
          var path = '';
          try {
            protocol = (window.location && window.location.protocol) || '';
            href = (window.location && window.location.href) || '';
            host = (window.location && window.location.hostname || '').trim().toLowerCase().replace(/^\[|\]$/g, '').replace(/^www\./, '');
            path = (window.location && window.location.pathname || '').toLowerCase();
          } catch (e) { return; }

          if (protocol !== 'http:' && protocol !== 'https:' && href !== 'about:srcdoc') return;

          // 1. Check denylist FIRST before touching any state or requesting Dark Reader
          if (host) {
            if (host === 'challenges.cloudflare.com' ||
                host === 'hcaptcha.com' || host.slice(-13) === '.hcaptcha.com' ||
                host === 'recaptcha.net' || host.slice(-14) === '.recaptcha.net' ||
                host === 'arkoselabs.com' || host.slice(-15) === '.arkoselabs.com' ||
                host === 'funcaptcha.com' || host.slice(-15) === '.funcaptcha.com') {
              return;
            }
            if ((host === 'google.com' || host === 'gstatic.com') && path.indexOf('/recaptcha') === 0) return;
            if (host === 'js.stripe.com' || host === 'hooks.stripe.com' || host === 'checkout.stripe.com' ||
                host === 'paypal.com' || host.slice(-11) === '.paypal.com' ||
                host === 'braintreegateway.com' || host.slice(-21) === '.braintreegateway.com' ||
                host === 'pay.google.com' || host === 'applepay.cdn-apple.com') {
              return;
            }
            if ((host === 'youtube.com' || host === 'youtube-nocookie.com') && path.indexOf('/embed') === 0) return;
            if (host === 'player.vimeo.com' ||
                host === 'player.twitch.tv' || host === 'clips.twitch.tv' || host === 'embed.twitch.tv' ||
                host === 'streamable.com' ||
                (host === 'dailymotion.com' && path.indexOf('/embed') === 0) ||
                (host === 'open.spotify.com' && path.indexOf('/embed') === 0)) {
              return;
            }
          }

          var ch = window.$ISOLATED_CHANNEL_NAME || window.SwiftfoxNativeChannel;
          if (!ch || typeof ch.postMessage !== 'function') return;
          try {
            ch.postMessage(JSON.stringify({ channel: 'subframeDarkRequest', href: href }));
          } catch (e) {}
        })();
    """.trimIndent()

    /**
     * Isolated-world media playback & MediaSession metadata observer registered at `DOCUMENT_START`.
     * Traverses open Shadow DOMs and avoids exposing `window.__swiftfoxLastMedia` in the page world.
     */
    fun buildIsolatedMediaObserverScript(): String = """
        (function() {
          if (window !== window.top) return;
          if (window.__sfIsoMediaInstalled) return;
          window.__sfIsoMediaInstalled = true;

          var lastMedia = null;
          var ch = window.$ISOLATED_CHANNEL_NAME || window.SwiftfoxNativeChannel;
          var boundPost = (ch && typeof ch.postMessage === 'function') ? ch.postMessage.bind(ch) : null;
          var debounceTimer = null;

          function collectMedia(root, out) {
            if (!root || out.length >= 32) return;
            try {
              var els = root.querySelectorAll('audio, video');
              for (var i = 0; i < els.length && out.length < 32; i++) out.push(els[i]);
              var all = root.querySelectorAll('*');
              var limit = Math.min(all.length, 400);
              for (var j = 0; j < limit && out.length < 32; j++) {
                if (all[j].shadowRoot) collectMedia(all[j].shadowRoot, out);
              }
            } catch (e) {}
          }

          function scanAndNotify(evt) {
            try {
              if (evt && evt.target && (evt.target.tagName === 'VIDEO' || evt.target.tagName === 'AUDIO')) {
                if (evt.type === 'play' || evt.type === 'playing') lastMedia = evt.target;
              }
              var els = [];
              collectMedia(document, els);
              var playing = false;
              var hasVideo = false;
              for (var i = 0; i < els.length; i++) {
                var el = els[i];
                var isActive = !el.paused && !el.ended &&
                  (el.readyState >= 1 || (evt && evt.type === 'playing' && evt.target === el));
                if (isActive) {
                  playing = true;
                  lastMedia = el;
                  if (el.tagName === 'VIDEO' && (el.videoWidth > 0 || el.clientHeight > 60)) {
                    hasVideo = true;
                  }
                }
              }
              var title = document.title || '';
              var artist = '';
              try {
                var ms = navigator.mediaSession;
                if (ms && ms.metadata) {
                  if (ms.metadata.title) title = ms.metadata.title;
                  if (ms.metadata.artist) artist = ms.metadata.artist;
                }
              } catch (e) {}
              if (!boundPost) {
                var cur = window.$ISOLATED_CHANNEL_NAME || window.SwiftfoxNativeChannel;
                if (cur && typeof cur.postMessage === 'function') boundPost = cur.postMessage.bind(cur);
              }
              if (boundPost) {
                boundPost(JSON.stringify({
                  channel: 'mediaIso',
                  isPlaying: playing,
                  hasVideo: hasVideo,
                  title: artist ? (title + ' — ' + artist) : title
                }));
              }
            } catch (e) {}
          }

          function onEvent(evt) {
            if (debounceTimer) clearTimeout(debounceTimer);
            debounceTimer = setTimeout(function() { scanAndNotify(evt); }, 40);
          }

          document.addEventListener('play', onEvent, true);
          document.addEventListener('playing', onEvent, true);
          document.addEventListener('pause', onEvent, true);
          document.addEventListener('ended', onEvent, true);
          document.addEventListener('emptied', onEvent, true);

          window.__sfControlMedia = function(pause) {
            try {
              var els = [];
              collectMedia(document, els);
              if (pause) {
                for (var i = 0; i < els.length; i++) {
                  try { els[i].pause(); } catch (e) {}
                }
              } else {
                var target = (lastMedia && lastMedia.isConnected) ? lastMedia : (els[0] || null);
                if (target) {
                  var p = target.play();
                  if (p && typeof p.catch === 'function') p.catch(function() {});
                }
              }
            } catch (e) {}
          };

          if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', function() { scanAndNotify(null); }, { once: true });
          } else {
            scanAndNotify(null);
          }
        })();
    """.trimIndent()

    /**
     * Lightweight isolated-world DOM observer extracting `<link rel="icon">` / `apple-touch-icon`
     * URLs from the live page so FaviconRepository fetches exact icons without re-downloading HTML.
     */
    fun buildDomFaviconObserverScript(): String = """
        (function() {
          if (window !== window.top) return;
          if (!location || (location.protocol !== 'http:' && location.protocol !== 'https:')) return;
          if (window.__sfFaviconObs) return;
          window.__sfFaviconObs = true;

          function reportIcons() {
            try {
              var links = document.querySelectorAll(
                'link[rel="apple-touch-icon" i], link[rel="apple-touch-icon-precomposed" i], link[rel~="icon" i], link[rel="shortcut icon" i]'
              );
              if (!links || links.length === 0) return;
              var urls = [];
              var seen = Object.create(null);
              for (var i = 0; i < links.length && urls.length < 8; i++) {
                var href = links[i].getAttribute('href');
                if (!href) continue;
                var abs = '';
                try { abs = new URL(href, location.href).href; } catch (e) { continue; }
                if ((abs.indexOf('http://') === 0 || abs.indexOf('https://') === 0) && !seen[abs]) {
                  seen[abs] = true;
                  urls.push(abs);
                }
              }
              if (urls.length === 0) return;
              var ch = window.$ISOLATED_CHANNEL_NAME || window.SwiftfoxNativeChannel;
              if (ch && typeof ch.postMessage === 'function') {
                ch.postMessage(JSON.stringify({
                  channel: 'domFavicons',
                  pageUrl: location.href,
                  urls: urls
                }));
              }
            } catch (e) {}
          }

          if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', reportIcons, { once: true });
          } else {
            reportIcons();
          }
          window.addEventListener('load', reportIcons, { once: true });
        })();
    """.trimIndent()
}
