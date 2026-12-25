/* NanoKernel Mini-App bridge runtime. Single source of truth; see SDD §4.2. */
(function () {
  'use strict';
  if (window.NanoKernel) return;

  // shortcut: fixed 30 s timeout per request, make it per-action if long-running actions appear
  var REQUEST_TIMEOUT_MS = 30000;
  var INTERNAL_ERROR = -32603;

  var pendingRequests = new Map();
  var eventListeners = new Map();
  var counter = 0;
  var wiredDispatch = null;

  function nextId() {
    if (window.crypto && typeof window.crypto.randomUUID === 'function') return window.crypto.randomUUID();
    return 'req_' + (++counter) + '_' + Math.random().toString(36).slice(2);
  }

  function nativeDispatch() {
    var dispatch = window.__nanokernel_native_dispatch;
    if (dispatch && dispatch !== wiredDispatch) {
      wiredDispatch = dispatch;
      try {
        // Primary transport (WebMessageListener) replies arrive as messages.
        dispatch.onmessage = function (e) { onResponse(e.data); };
      } catch (_) {
        // Fallback @JavascriptInterface object: replies come through evaluateJavascript instead.
      }
    }
    return dispatch;
  }

  function onResponse(responseJson) {
    var response;
    try {
      response = JSON.parse(responseJson);
    } catch (e) {
      console.error('[NanoKernel Bridge] Bad response:', e);
      return;
    }
    var pending = pendingRequests.get(response.id);
    if (!pending) return;
    pendingRequests.delete(response.id);
    clearTimeout(pending.timer);
    if (response.error) pending.reject(response.error);
    else pending.resolve(response.result);
  }

  function onEvent(eventJson) {
    var message;
    try {
      message = JSON.parse(eventJson);
    } catch (e) {
      console.error('[NanoKernel Bridge] Bad event:', e);
      return;
    }
    var listeners = eventListeners.get(message.event);
    if (!listeners) return;
    Array.from(listeners).forEach(function (callback) {
      try {
        callback(message.data);
      } catch (e) {
        console.error('[NanoKernel Bridge] Listener error:', e);
      }
    });
  }

  function invoke(action, params) {
    return new Promise(function (resolve, reject) {
      var dispatch = nativeDispatch();
      if (!dispatch) {
        reject({ code: INTERNAL_ERROR, message: 'Native bridge endpoint is not available' });
        return;
      }
      var id = nextId();
      var timer = setTimeout(function () {
        if (pendingRequests.delete(id)) reject({ code: INTERNAL_ERROR, message: 'Request timed out' });
      }, REQUEST_TIMEOUT_MS);
      pendingRequests.set(id, { resolve: resolve, reject: reject, timer: timer });
      try {
        dispatch.postMessage(JSON.stringify({ jsonrpc: '2.0', id: id, action: action, params: params || {} }));
      } catch (e) {
        pendingRequests.delete(id);
        clearTimeout(timer);
        reject({ code: INTERNAL_ERROR, message: 'Failed to post request' });
      }
    });
  }

  function on(event, callback) {
    if (!eventListeners.has(event)) eventListeners.set(event, new Set());
    eventListeners.get(event).add(callback);
    return function unsubscribe() {
      var listeners = eventListeners.get(event);
      if (listeners) listeners.delete(callback);
    };
  }

  function defineLocked(name, value) {
    Object.defineProperty(window, name, { value: value, writable: false, configurable: false, enumerable: false });
  }

  defineLocked('__nanokernel_js_callback', onResponse);
  defineLocked('__nanokernel_js_event', onEvent);
  defineLocked('NanoKernel', Object.freeze({ invoke: invoke, on: on }));
  nativeDispatch();
})();
