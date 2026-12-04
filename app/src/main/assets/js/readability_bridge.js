(function (ReadabilityCtor) {
  var CHROME_TAGS = {
    NAV: true,
    DIALOG: true,
    MENU: true,
    SELECT: true,
    BUTTON: true,
    FORM: true
  };

  var CHROME_ROLES = {
    navigation: true,
    menu: true,
    menubar: true,
    dialog: true,
    alertdialog: true,
    search: true,
    banner: true,
    contentinfo: true,
    toolbar: true,
    button: true,
    tablist: true
  };

  var NOISE_CLASS_RE = /(?:^|[\s_-])(share|sharing|social[-_]?share|social[-_]?links|social[-_]?icons|post[-_]?share|entry[-_]?share|breadcrumb|breadcrumbs|scoreboard|score[-_]?ticker|game[-_]?ticker|ticker|navbar|nav[-_]?bar|site[-_]?nav|mobile[-_]?menu|dropdown[-_]?menu|popover|cookie[-_]?banner|newsletter[-_]?signup|author[-_]?avatar)(?:$|[\s_-])/i;

  var ICON_IMG_RE = /(?:^|[\s_\/-])(icon|avatar|gravatar|emoji|smiley|share|social|badge|logo|crest|emblem|favicon)(?:$|[\s_\/.-])/i;

  function resolveRelativeUrl(rawUrl, baseUrl) {
    if (!rawUrl) return rawUrl;
    var trimmed = String(rawUrl).trim();
    if (!trimmed) return trimmed;
    if (/^(#|javascript:|data:|blob:|mailto:|tel:)/i.test(trimmed)) {
      return trimmed;
    }
    try {
      return new URL(trimmed, baseUrl).href;
    } catch (e) {
      return rawUrl;
    }
  }

  function firstUrlFromSrcset(srcset) {
    if (!srcset) return '';
    var s = String(srcset).trim();
    var i = 0;
    var len = s.length;
    while (i < len) {
      while (i < len && (/\s/.test(s[i]) || s[i] === ',')) i++;
      if (i >= len) break;
      var start = i;
      while (i < len && !/\s/.test(s[i])) {
        if (s[i] === ',' && (i + 1 >= len || /\s/.test(s[i + 1]))) {
          break;
        }
        i++;
      }
      var candidate = s.slice(start, i).replace(/,+$/, '');
      var inParens = false;
      while (i < len) {
        var c = s[i];
        if (c === '(') inParens = true;
        else if (c === ')') inParens = false;
        else if (c === ',' && !inParens) {
          i++;
          break;
        }
        i++;
      }
      if (candidate && !/^\d+(?:\.\d+)?[wx]$/i.test(candidate) && !/^data:/i.test(candidate)) {
        return candidate;
      }
    }
    return '';
  }

  function hasLazyImageSource(img) {
    return !!(
      img.getAttribute('data-src') ||
      img.getAttribute('data-original') ||
      img.getAttribute('data-lazy-src') ||
      img.getAttribute('data-actualsrc') ||
      img.getAttribute('data-srcset') ||
      img.getAttribute('srcset') ||
      (img.getAttribute('loading') || '').toLowerCase() === 'lazy'
    );
  }

  function isProtectedArticleContainer(liveEl) {
    if (!liveEl || liveEl.nodeType !== 1) return false;
    var tag = liveEl.tagName;
    if (tag === 'BODY' || tag === 'HTML' || tag === 'MAIN' || tag === 'ARTICLE') {
      return true;
    }
    if (liveEl.querySelector && liveEl.querySelector('article, main, [itemprop="articleBody"]')) {
      return true;
    }
    var ps = liveEl.querySelectorAll ? liveEl.querySelectorAll('p') : null;
    if (ps && ps.length >= 2) {
      var substantialCount = 0;
      var totalLen = 0;
      for (var i = 0; i < ps.length; i++) {
        var tLen = (ps[i].textContent || '').trim().length;
        if (tLen >= 80) {
          substantialCount++;
          totalLen += tLen;
          if (substantialCount >= 2 && totalLen >= 250) {
            return true;
          }
        }
      }
    }
    return false;
  }

  function getElementClassAndId(el) {
    var cls = '';
    if (typeof el.className === 'string') {
      cls = el.className;
    } else if (el.getAttribute) {
      cls = el.getAttribute('class') || '';
    }
    var id = el.id || '';
    return (cls + ' ' + id).trim();
  }

  function isPlaceholderImageSrc(rawSrc) {
    var src = (rawSrc || '').trim();
    return !src || /^data:image\//i.test(src) || src === 'about:blank';
  }

  function pruneAndAnnotateClone(liveNode, cloneNode, viewportW) {
    if (!liveNode || !cloneNode) return;
    var liveChildren = liveNode.childNodes;
    var cloneChildren = cloneNode.childNodes;
    if (!liveChildren || !cloneChildren) return;
    var count = Math.min(liveChildren.length, cloneChildren.length);

    for (var i = count - 1; i >= 0; i--) {
      var liveChild = liveChildren[i];
      var cloneChild = cloneChildren[i];
      if (!liveChild || !cloneChild || liveChild.nodeType !== 1 || cloneChild.nodeType !== 1) {
        continue;
      }

      var tag = liveChild.tagName;
      if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'IFRAME' || tag === 'SVG' || tag === 'TEMPLATE') {
        if (cloneChild.parentNode) {
          cloneChild.parentNode.removeChild(cloneChild);
        }
        continue;
      }
      if (tag === 'NOSCRIPT' || tag === 'SOURCE') {
        continue;
      }

      var computed = null;
      try {
        computed = window.getComputedStyle ? window.getComputedStyle(liveChild) : null;
      } catch (e) {
        computed = null;
      }

      var rect = null;
      try {
        rect = liveChild.getBoundingClientRect ? liveChild.getBoundingClientRect() : null;
      } catch (e) {
        rect = null;
      }

      // 1) Remove elements hidden via computed CSS (e.g. collapsed dropdowns/scoreboards/drawers)
      if (tag !== 'IMG' && tag !== 'PICTURE' && tag !== 'BR') {
        var isCssHidden = computed && (
          computed.display === 'none' ||
          computed.visibility === 'hidden' ||
          computed.visibility === 'collapse' ||
          (computed.opacity === '0' && computed.pointerEvents === 'none')
        );
        var isCollapsedOverflow = computed && rect &&
          (computed.overflow === 'hidden' || computed.overflowY === 'hidden' || computed.overflow === 'clip') &&
          (rect.width <= 1 || rect.height <= 1);
        var isZeroBox = rect && rect.width === 0 && rect.height === 0 &&
          (!computed || computed.display !== 'contents') &&
          !(liveChild.querySelector && liveChild.querySelector('img, picture'));
        var isOffscreenDrawer = computed && rect && viewportW > 0 &&
          (computed.position === 'fixed' || computed.position === 'absolute') &&
          (rect.right <= -20 || rect.left >= viewportW + 20);

        if ((isCssHidden || isCollapsedOverflow || isZeroBox || isOffscreenDrawer) &&
          !isProtectedArticleContainer(liveChild)
        ) {
          if (cloneChild.parentNode) {
            cloneChild.parentNode.removeChild(cloneChild);
          }
          continue;
        }
      }

      // 2) Handle <img> elements using live rendered CSS dimensions
      if (tag === 'IMG') {
        if (computed && (computed.display === 'none' || computed.visibility === 'hidden')) {
          if (cloneChild.parentNode) {
            cloneChild.parentNode.removeChild(cloneChild);
          }
          continue;
        }
        var rawSrc = (liveChild.getAttribute('src') || '').trim();
        var isUnloadedLazy = hasLazyImageSource(liveChild) &&
          (isPlaceholderImageSrc(rawSrc) || !liveChild.complete || liveChild.naturalWidth === 0);
        if (isUnloadedLazy) {
          var lazyAttrW = parseInt(liveChild.getAttribute('width') || '', 10);
          var lazyAttrH = parseInt(liveChild.getAttribute('height') || '', 10);
          if (!isNaN(lazyAttrW) && !isNaN(lazyAttrH) && Math.max(lazyAttrW, lazyAttrH) <= 64) {
            if (cloneChild.parentNode) {
              cloneChild.parentNode.removeChild(cloneChild);
            }
          }
          continue;
        }

        var w = rect ? Math.round(rect.width) : 0;
        var h = rect ? Math.round(rect.height) : 0;
        var imgMeta = (
          getElementClassAndId(liveChild) + ' ' +
          (liveChild.getAttribute('alt') || '') + ' ' +
          rawSrc
        ).toLowerCase();

        if (w > 0 && h > 0) {
          var maxDim = Math.max(w, h);
          var minDim = Math.min(w, h);
          var isTinyIcon = maxDim <= 72 || (minDim <= 36 && maxDim <= 200);
          var isIconGraphic = maxDim <= 140 && ICON_IMG_RE.test(imgMeta);
          var isSvgIcon = maxDim <= 140 && /\.svg(?:[?#]|$)/i.test(rawSrc);

          if (isTinyIcon || isIconGraphic || isSvgIcon) {
            if (cloneChild.parentNode) {
              cloneChild.parentNode.removeChild(cloneChild);
            }
            continue;
          }

          cloneChild.setAttribute('data-sf-w', String(w));
          cloneChild.setAttribute('data-sf-h', String(h));
        } else {
          var attrW = parseInt(liveChild.getAttribute('width') || '', 10);
          var attrH = parseInt(liveChild.getAttribute('height') || '', 10);
          if (!isNaN(attrW) && !isNaN(attrH) && Math.max(attrW, attrH) <= 64) {
            if (cloneChild.parentNode) {
              cloneChild.parentNode.removeChild(cloneChild);
            }
            continue;
          }
          if (liveChild.complete && liveChild.naturalWidth === 0 && !hasLazyImageSource(liveChild)) {
            if (cloneChild.parentNode) {
              cloneChild.parentNode.removeChild(cloneChild);
            }
            continue;
          }
        }
        continue;
      }

      // 3) Remove non-article UI chrome, hidden attributes, and navigation/share widgets
      var role = (liveChild.getAttribute('role') || '').trim().toLowerCase();
      var isHiddenAttr = liveChild.hasAttribute('hidden') || liveChild.getAttribute('aria-hidden') === 'true';
      var isChromeTag = !!CHROME_TAGS[tag];
      var isChromeRole = !!CHROME_ROLES[role];
      var isSiteHeaderOrFooter =
        (tag === 'HEADER' || tag === 'FOOTER') &&
        !(liveChild.closest && liveChild.closest('article')) &&
        (tag === 'FOOTER' || !!(liveChild.querySelector && liveChild.querySelector('nav')) || !(liveChild.querySelector && liveChild.querySelector('h1')));

      if (isHiddenAttr || isChromeTag || isChromeRole || isSiteHeaderOrFooter) {
        if (!isProtectedArticleContainer(liveChild)) {
          if (cloneChild.parentNode) {
            cloneChild.parentNode.removeChild(cloneChild);
          }
          continue;
        }
      }

      var classId = getElementClassAndId(liveChild);
      if (classId && NOISE_CLASS_RE.test(classId)) {
        var textLen = (liveChild.textContent || '').trim().length;
        if (textLen < 600 &&
          !(liveChild.querySelector && liveChild.querySelector('h1')) &&
          !isProtectedArticleContainer(liveChild)
        ) {
          if (cloneChild.parentNode) {
            cloneChild.parentNode.removeChild(cloneChild);
          }
          continue;
        }
      }

      // Recurse into surviving children
      pruneAndAnnotateClone(liveChild, cloneChild, viewportW);
    }
  }

  function promoteLazyImages(root) {
    var images = root.querySelectorAll('img');
    for (var i = 0; i < images.length; i++) {
      var img = images[i];
      var src = (img.getAttribute('src') || '').trim();
      var isPlaceholder = !src || /^data:image\//i.test(src) || src === 'about:blank';
      if (isPlaceholder) {
        var lazy =
          img.getAttribute('data-src') ||
          img.getAttribute('data-original') ||
          img.getAttribute('data-lazy-src') ||
          img.getAttribute('data-actualsrc') ||
          firstUrlFromSrcset(img.getAttribute('data-srcset')) ||
          firstUrlFromSrcset(img.getAttribute('srcset'));
        if (!lazy && img.parentElement && img.parentElement.tagName === 'PICTURE') {
          var sources = img.parentElement.querySelectorAll('source[srcset], source[data-srcset]');
          for (var s = 0; s < sources.length; s++) {
            lazy = firstUrlFromSrcset(sources[s].getAttribute('srcset') || sources[s].getAttribute('data-srcset'));
            if (lazy) break;
          }
        }
        if (lazy) {
          img.setAttribute('src', lazy.trim());
        }
      }
    }
  }

  function hasVisiblePasswordInput() {
    var pwInputs = document.querySelectorAll('input[type="password"]');
    for (var i = 0; i < pwInputs.length; i++) {
      var input = pwInputs[i];
      if (input.offsetWidth > 0 || input.offsetHeight > 0 ||
          (input.getClientRects && input.getClientRects().length > 0)) {
        return true;
      }
    }
    return false;
  }

  function isReadable() {
    try {
      if (!document || !document.body) {
        return false;
      }

      var pathname = (window.location && window.location.pathname)
        ? window.location.pathname.toLowerCase()
        : '';
      if (/(?:^|\/)(login|signin|sign-in|signup|sign-up|register|auth|oauth|sso|checkout|cart|search|settings|preferences|forgot-password|reset-password)(?:\/|$)/.test(pathname)) {
        return false;
      }

      var hasPw = hasVisiblePasswordInput();
      var minParaChars = hasPw ? 800 : 420;
      var paragraphs = document.querySelectorAll('p');
      var paragraphLength = 0;
      var paragraphCount = 0;
      for (var i = 0; i < paragraphs.length; i++) {
        var p = paragraphs[i];
        if (p.closest) {
          if (p.closest('nav, footer')) continue;
          var parentForm = p.closest('form');
          if (parentForm && parentForm.querySelector('input[type="password"], input[type="email"]')) {
            continue;
          }
        }
        var pText = (p.textContent || '').trim();
        if (pText.length > 0) {
          paragraphLength += pText.length;
          paragraphCount++;
          if (paragraphCount >= 2 && paragraphLength >= minParaChars) {
            return true;
          }
        }
      }

      var minContainerChars = hasPw ? 800 : 600;
      var containers = document.querySelectorAll('article, main');
      var maxContainerLength = 0;
      var articleLength = 0;
      for (var j = 0; j < containers.length; j++) {
        var el = containers[j];
        var elText = (el.textContent || '').trim();
        if (elText.length > maxContainerLength) {
          maxContainerLength = elText.length;
          if (maxContainerLength >= minContainerChars) {
            return true;
          }
        }
        if (el.tagName === 'ARTICLE' &&
            !(el.parentElement && el.parentElement.closest && el.parentElement.closest('article'))) {
          articleLength += elText.length;
        }
      }

      if (hasPw && paragraphLength < 800 && maxContainerLength < 800) {
        return false;
      }

      if ((paragraphLength >= 420 || articleLength >= 420) && paragraphCount >= 2) {
        return true;
      }
      if (maxContainerLength >= 600) {
        return true;
      }

      return false;
    } catch (e) {
      return false;
    }
  }

  function extractArticle() {
    try {
      if (typeof ReadabilityCtor !== 'function' || !document || !document.documentElement) {
        return null;
      }

      var clone = document.cloneNode(true);
      var baseUrl = document.baseURI || (window.location ? window.location.href : '');

      // Prune CSS-hidden dropdowns, UI chrome, and tiny icons while stamping live CSS
      // dimensions onto surviving images before Readability scores the detached clone.
      if (document.body && clone.body) {
        var viewportW = window.innerWidth || document.documentElement.clientWidth || 0;
        pruneAndAnnotateClone(document.body, clone.body, viewportW);
      }

      promoteLazyImages(clone);

      if (baseUrl) {
        var anchors = clone.querySelectorAll('a[href]');
        for (var i = 0; i < anchors.length; i++) {
          var rawHref = anchors[i].getAttribute('href');
          var resolvedHref = resolveRelativeUrl(rawHref, baseUrl);
          if (resolvedHref && resolvedHref !== rawHref) {
            anchors[i].setAttribute('href', resolvedHref);
          }
        }

        var images = clone.querySelectorAll('img[src]');
        for (var j = 0; j < images.length; j++) {
          var rawSrc = images[j].getAttribute('src');
          var resolvedSrc = resolveRelativeUrl(rawSrc, baseUrl);
          if (resolvedSrc && resolvedSrc !== rawSrc) {
            images[j].setAttribute('src', resolvedSrc);
          }
        }
      }

      // Preserve <noscript> so Readability._unwrapNoscriptImages can recover lazy fallback images.
      var stripNodes = clone.querySelectorAll('script, style, iframe');
      for (var k = 0; k < stripNodes.length; k++) {
        var node = stripNodes[k];
        if (node.parentNode) {
          node.parentNode.removeChild(node);
        }
      }

      var article = new ReadabilityCtor(clone).parse();
      if (!article || !article.content || !String(article.content).trim()) {
        return null;
      }

      var plainText = (article.textContent || '').trim();
      if (!plainText) {
        return null;
      }

      var wordCount = 0;
      var inWord = false;
      for (var w = 0; w < plainText.length; w++) {
        var code = plainText.charCodeAt(w);
        var isWs = code <= 32 && (code === 32 || code === 10 || code === 13 || code === 9 || code === 12);
        if (isWs || (code > 127 && /\s/.test(plainText.charAt(w)))) {
          inWord = false;
        } else if (!inWord) {
          inWord = true;
          wordCount++;
        }
      }
      if (wordCount === 0) {
        return null;
      }

      var readingTimeMinutes = Math.max(1, Math.round(wordCount / 220));

      return JSON.stringify({
        title: (article.title || document.title || '').trim(),
        byline: article.byline ? String(article.byline).trim() || null : null,
        siteName: article.siteName ? String(article.siteName).trim() || null : null,
        htmlContent: article.content,
        wordCount: wordCount,
        readingTimeMinutes: readingTimeMinutes,
        url: window.location ? window.location.href : ''
      });
    } catch (e) {
      return null;
    }
  }

  return {
    isReadable: isReadable,
    extractArticle: extractArticle
  };
})
