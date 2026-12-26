(function (runtimeKey, bridgeToken) {
  'use strict';
  if (!runtimeKey || !bridgeToken || Object.prototype.hasOwnProperty.call(window, runtimeKey)) {
    return;
  }

  // Capture built-ins & native channel references at init so page JS cannot monkey-patch them
  const nativeHasOwn = Object.prototype.hasOwnProperty;
  const nativeObjectCreate = Object.create;
  const nativeObjectDefineProperty = Object.defineProperty;
  const nativeObjectAssign = Object.assign;
  const nativeObjectKeys = Object.keys;
  const nativeObjectFreeze = Object.freeze;
  const nativeArrayIsArray = Array.isArray;
  const nativePromise = Promise;
  const nativePromiseResolve = Promise.resolve.bind(Promise);
  const nativeSetTimeout = setTimeout;
  const nativeString = String;
  const nativeError = Error;
  const nativeJsonStringify = JSON.stringify;
  const nativeJsonParse = JSON.parse;
  const initialChannel = window.SwiftfoxNativeChannel;
  const boundPostMessage =
    initialChannel && typeof initialChannel.postMessage === 'function'
      ? initialChannel.postMessage.bind(initialChannel)
      : null;

  const pendingXhr = nativeObjectCreate(null);
  const ranScripts = nativeObjectCreate(null);
  let xhrSeq = 0;

  function postGm(action, fields) {
    let pageUrl = '';
    try {
      pageUrl = window.location && window.location.href ? nativeString(window.location.href) : '';
    } catch (_e) {}
    const payload = nativeObjectAssign(
      { channel: 'gm', token: bridgeToken, action: action, pageUrl: pageUrl },
      fields
    );
    if (boundPostMessage) {
      boundPostMessage(nativeJsonStringify(payload));
      return true;
    }
    const ch = window.SwiftfoxNativeChannel;
    if (!ch || typeof ch.postMessage !== 'function') {
      return false;
    }
    ch.postMessage(nativeJsonStringify(payload));
    return true;
  }

  function hasOwn(obj, key) {
    return nativeHasOwn.call(obj, key);
  }

  function claimRun(token, runKey) {
    if (!bridgeToken || token !== bridgeToken) {
      return false;
    }
    const k = nativeString(runKey || '');
    if (!k || k === '__proto__' || ranScripts[k]) {
      return false;
    }
    ranScripts[k] = true;
    return true;
  }

  function hasRun(token, runKey) {
    if (!bridgeToken || token !== bridgeToken) {
      return false;
    }
    const k = nativeString(runKey || '');
    return !!(k && k !== '__proto__' && ranScripts[k]);
  }

  function cloneStorage(initialStorage) {
    const storage = nativeObjectCreate(null);
    if (initialStorage && typeof initialStorage === 'object') {
      const keys = nativeObjectKeys(initialStorage);
      for (let i = 0; i < keys.length; i++) {
        const k = keys[i];
        if (k !== '__proto__') {
          storage[k] = initialStorage[k];
        }
      }
    }
    return storage;
  }

  function resolveXhrInternal(reqId, eventName, payloadJson) {
    const entry = pendingXhr[reqId];
    if (!entry || entry.aborted) {
      return;
    }

    let payload = {};
    if (typeof payloadJson === 'string') {
      try {
        payload = nativeJsonParse(payloadJson) || {};
      } catch (_e) {
        payload = {};
      }
    } else if (payloadJson && typeof payloadJson === 'object') {
      payload = payloadJson;
    }

    const isTerminal =
      eventName === 'onload' ||
      eventName === 'onerror' ||
      eventName === 'ontimeout' ||
      eventName === 'onabort';
    if (isTerminal) {
      delete pendingXhr[reqId];
    }

    const text = typeof payload.responseText === 'string' ? payload.responseText : '';
    const base64 = typeof payload.responseBase64 === 'string' ? payload.responseBase64 : '';
    let parsedResponse = text;
    if (entry.responseType === 'json') {
      try {
        parsedResponse = text ? nativeJsonParse(text) : null;
      } catch (_e) {
        parsedResponse = null;
      }
    } else if (entry.responseType === 'arraybuffer' || entry.responseType === 'blob') {
      try {
        const binStr = atob(base64);
        const bytes = new Uint8Array(binStr.length);
        for (let i = 0; i < binStr.length; i++) {
          bytes[i] = binStr.charCodeAt(i);
        }
        if (entry.responseType === 'blob' && typeof Blob === 'function') {
          parsedResponse = new Blob([bytes], {
            type: typeof payload.contentType === 'string' ? payload.contentType : 'application/octet-stream'
          });
        } else {
          parsedResponse = bytes.buffer;
        }
      } catch (_e) {
        parsedResponse = null;
      }
    }

    const response = {
      status: typeof payload.status === 'number' ? payload.status : 0,
      statusText: typeof payload.statusText === 'string' ? payload.statusText : '',
      responseText: text,
      response: parsedResponse,
      responseHeaders: typeof payload.responseHeaders === 'string' ? payload.responseHeaders : '',
      finalUrl: typeof payload.finalUrl === 'string' ? payload.finalUrl : '',
      readyState: typeof payload.readyState === 'number' ? payload.readyState : (isTerminal ? 4 : 0),
      error: payload.error
    };

    try {
      if (eventName === 'onload' && typeof entry.onreadystatechange === 'function') {
        entry.onreadystatechange(response);
      }
      const cb = entry[eventName];
      if (typeof cb === 'function') {
        cb(response);
      }
    } catch (err) {
      console.error('[Swiftfox GM_xmlhttpRequest callback]', err);
    }
  }

  function resolveXhr(token, reqId, eventName, payloadJson) {
    if (!bridgeToken || token !== bridgeToken) {
      return;
    }
    resolveXhrInternal(reqId, eventName, payloadJson);
  }

  function createApi(token, scriptId, meta, initialStorage, grants) {
    if (!bridgeToken || token !== bridgeToken) {
      throw new nativeError('Unauthorized Swiftfox GM runtime access');
    }

    const id = scriptId == null ? '' : nativeString(scriptId);
    const safeMeta = meta && typeof meta === 'object' ? meta : {};
    const storage = cloneStorage(initialStorage);
    const normalizedGrants = nativeArrayIsArray(grants)
      ? grants.slice()
      : (nativeArrayIsArray(safeMeta.grants) ? safeMeta.grants.slice() : []);

    const hasNoneGrant = normalizedGrants.indexOf('none') !== -1;
    const isLegacyDefaultGrants = normalizedGrants.length === 0;

    function isGranted(underscoreName, dotName) {
      if (hasNoneGrant) {
        return false;
      }
      if (isLegacyDefaultGrants) {
        // Legacy scripts with no @grant receive basic style/storage APIs, never network XHR.
        return underscoreName !== 'GM_xmlhttpRequest';
      }
      return (
        normalizedGrants.indexOf(underscoreName) !== -1 ||
        normalizedGrants.indexOf(dotName) !== -1
      );
    }

    const GM_info = {
      script: {
        id: id || safeMeta.id || '',
        name: safeMeta.name || '',
        namespace: safeMeta.namespace || '',
        version: safeMeta.version || '1.0',
        description: safeMeta.description || '',
        matches: nativeArrayIsArray(safeMeta.matches) ? safeMeta.matches.slice() : [],
        excludes: nativeArrayIsArray(safeMeta.excludes) ? safeMeta.excludes.slice() : [],
        'run-at': safeMeta.runAt || 'document-end',
        runAt: safeMeta.runAt || 'document-end',
        grants: normalizedGrants
      },
      scriptHandler: 'Swiftfox',
      version: '1.0'
    };

    function implAddStyle(css) {
      const cssText = css == null ? '' : nativeString(css);
      const style = document.createElement('style');
      style.setAttribute('data-swiftfox-style', '1');
      style.textContent = cssText;
      const target = document.head || document.documentElement;
      if (target) {
        target.appendChild(style);
      } else if (typeof document.addEventListener === 'function') {
        document.addEventListener(
          'DOMContentLoaded',
          function () {
            const readyTarget = document.head || document.documentElement;
            if (readyTarget) {
              readyTarget.appendChild(style);
            }
          },
          { once: true }
        );
      }
      return style;
    }

    function implGetValue(key, defaultValue) {
      const k = nativeString(key);
      if (hasOwn(storage, k) && storage[k] !== undefined) {
        return storage[k];
      }
      return defaultValue;
    }

    function implSetValue(key, value) {
      const k = nativeString(key);
      if (k === '__proto__') {
        return;
      }
      const normalizedVal = value === undefined ? null : value;
      let serialized;
      try {
        serialized = nativeJsonStringify(normalizedVal);
      } catch (_e) {
        return;
      }
      if (typeof serialized !== 'string') {
        return;
      }
      storage[k] = normalizedVal;
      postGm('setValue', {
        scriptId: id,
        key: k,
        valueJson: serialized
      });
    }

    function implDeleteValue(key) {
      const k = nativeString(key);
      delete storage[k];
      postGm('deleteValue', {
        scriptId: id,
        key: k
      });
    }

    function implListValues() {
      return nativeObjectKeys(storage);
    }

    function implXmlHttpRequest(details) {
      const opts = details && typeof details === 'object' ? details : {};
      const reqId = 'xhr_' + (++xhrSeq) + '_' + Date.now();
      const entry = {
        aborted: false,
        responseType: typeof opts.responseType === 'string' ? opts.responseType.toLowerCase() : '',
        onload: typeof opts.onload === 'function' ? opts.onload : null,
        onerror: typeof opts.onerror === 'function' ? opts.onerror : null,
        ontimeout: typeof opts.ontimeout === 'function' ? opts.ontimeout : null,
        onreadystatechange: typeof opts.onreadystatechange === 'function' ? opts.onreadystatechange : null,
        onabort: typeof opts.onabort === 'function' ? opts.onabort : null
      };
      pendingXhr[reqId] = entry;

      const reqHeaders = opts.headers && typeof opts.headers === 'object' ? nativeObjectAssign({}, opts.headers) : {};
      let serializedData = null;
      if (opts.data !== undefined && opts.data !== null) {
        if (typeof URLSearchParams === 'function' && opts.data instanceof URLSearchParams) {
          serializedData = opts.data.toString();
          if (!reqHeaders['Content-Type'] && !reqHeaders['content-type']) {
            reqHeaders['Content-Type'] = 'application/x-www-form-urlencoded;charset=UTF-8';
          }
        } else if (typeof FormData === 'function' && opts.data instanceof FormData) {
          const params = new URLSearchParams();
          opts.data.forEach(function (val, key) {
            if (typeof val === 'string') params.append(key, val);
          });
          serializedData = params.toString();
          if (!reqHeaders['Content-Type'] && !reqHeaders['content-type']) {
            reqHeaders['Content-Type'] = 'application/x-www-form-urlencoded;charset=UTF-8';
          }
        } else {
          serializedData = nativeString(opts.data);
        }
      }
      const payload = {
        method: opts.method ? nativeString(opts.method).toUpperCase() : 'GET',
        url: opts.url ? nativeString(opts.url) : '',
        headers: reqHeaders,
        data: serializedData,
        responseType: entry.responseType,
        anonymous: !!opts.anonymous,
        timeout: typeof opts.timeout === 'number' ? opts.timeout : 15000
      };

      const sent = postGm('xhr', {
        scriptId: id,
        reqId: reqId,
        requestJson: nativeJsonStringify(payload)
      });
      if (!sent) {
        nativeSetTimeout(function () {
          resolveXhrInternal(
            reqId,
            'onerror',
            nativeJsonStringify({
              status: 0,
              statusText: 'SwiftfoxNativeChannel unavailable',
              responseText: '',
              responseHeaders: '',
              finalUrl: payload.url,
              readyState: 4,
              error: 'SwiftfoxNativeChannel unavailable'
            })
          );
        }, 0);
      }

      return {
        abort: function () {
          const pending = pendingXhr[reqId];
          if (!pending) {
            return;
          }
          pending.aborted = true;
          delete pendingXhr[reqId];
          try {
            postGm('abortXhr', { reqId: reqId });
          } catch (_e) {}
          if (typeof pending.onabort === 'function') {
            try {
              pending.onabort({
                status: 0,
                statusText: 'Aborted',
                responseText: '',
                response: '',
                responseHeaders: '',
                finalUrl: payload.url,
                readyState: 4
              });
            } catch (err) {
              console.error('[Swiftfox GM_xmlhttpRequest onabort]', err);
            }
          }
        }
      };
    }

    const canAddStyle = isGranted('GM_addStyle', 'GM.addStyle');
    const canGetValue = isGranted('GM_getValue', 'GM.getValue');
    const canSetValue = isGranted('GM_setValue', 'GM.setValue');
    const canDeleteValue = isGranted('GM_deleteValue', 'GM.deleteValue');
    const canListValues = isGranted('GM_listValues', 'GM.listValues');
    const canXhr = isGranted('GM_xmlhttpRequest', 'GM.xmlHttpRequest');

    const GM = {
      info: GM_info
    };
    if (canAddStyle) {
      GM.addStyle = function (css) {
        return nativePromiseResolve(implAddStyle(css));
      };
    }
    if (canGetValue) {
      GM.getValue = function (key, defaultValue) {
        return nativePromiseResolve(implGetValue(key, defaultValue));
      };
    }
    if (canSetValue) {
      GM.setValue = function (key, value) {
        implSetValue(key, value);
        return nativePromiseResolve();
      };
    }
    if (canDeleteValue) {
      GM.deleteValue = function (key) {
        implDeleteValue(key);
        return nativePromiseResolve();
      };
    }
    if (canListValues) {
      GM.listValues = function () {
        return nativePromiseResolve(implListValues());
      };
    }
    if (canXhr) {
      GM.xmlHttpRequest = function (details) {
        const opts = details && typeof details === 'object' ? details : {};
        let handle = null;
        const promise = new nativePromise(function (resolve, reject) {
          const wrapped = nativeObjectAssign({}, opts, {
            onload: function (res) {
              try {
                if (typeof opts.onload === 'function') {
                  opts.onload(res);
                }
              } finally {
                resolve(res);
              }
            },
            onerror: function (res) {
              try {
                if (typeof opts.onerror === 'function') {
                  opts.onerror(res);
                }
              } finally {
                reject(res);
              }
            },
            ontimeout: function (res) {
              try {
                if (typeof opts.ontimeout === 'function') {
                  opts.ontimeout(res);
                }
              } finally {
                reject(res);
              }
            },
            onabort: function (res) {
              try {
                if (typeof opts.onabort === 'function') {
                  opts.onabort(res);
                }
              } finally {
                reject(res);
              }
            }
          });
          handle = implXmlHttpRequest(wrapped);
        });
        promise.abort = handle && typeof handle.abort === 'function' ? handle.abort : function () {};
        return promise;
      };
    }

    return {
      GM_info: GM_info,
      unsafeWindow: window,
      GM_addStyle: canAddStyle ? implAddStyle : undefined,
      GM_getValue: canGetValue ? implGetValue : undefined,
      GM_setValue: canSetValue ? implSetValue : undefined,
      GM_deleteValue: canDeleteValue ? implDeleteValue : undefined,
      GM_listValues: canListValues ? implListValues : undefined,
      GM_xmlhttpRequest: canXhr ? implXmlHttpRequest : undefined,
      GM: GM
    };
  }

  const runtimeApi = nativeObjectFreeze({
    claimRun: claimRun,
    hasRun: hasRun,
    createApi: createApi,
    resolveXhr: resolveXhr
  });
  try {
    nativeObjectDefineProperty(window, runtimeKey, {
      value: runtimeApi,
      writable: false,
      configurable: false,
      enumerable: false
    });
  } catch (e) {
    window[runtimeKey] = runtimeApi;
  }
})
