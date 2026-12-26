// Coffee Express: offline demo Mini-App for NanoKernel. window.NanoKernel comes from the host bridge.
(function () {
  'use strict';

  var MENU = [
    { id: 'espresso', name: 'Espresso', note: 'Double shot, 60 ml', price: 39000 },
    { id: 'phin', name: 'Phin coffee', note: 'Slow drip with condensed milk, iced', price: 35000 },
    { id: 'latte', name: 'Oat latte', note: 'Espresso and steamed oat milk, 300 ml', price: 55000 },
    { id: 'coldbrew', name: 'Cold brew', note: '18-hour steep, served over ice', price: 49000 },
    { id: 'croissant', name: 'Butter croissant', note: 'Baked every morning', price: 32000 }
  ];
  var STORES = [
    { id: 'nguyen-hue', name: 'Nguyen Hue', lat: 10.7743, lon: 106.7038 },
    { id: 'thao-dien', name: 'Thao Dien', lat: 10.8030, lon: 106.7340 },
    { id: 'phu-my-hung', name: 'Phu My Hung', lat: 10.7290, lon: 106.7190 }
  ];
  var CART_KEY = 'cart';
  var CARD_FLAG_KEY = 'hasSavedCard';
  var CARD_KEY = 'paymentToken';
  var MAX_QTY = 9;

  var state = { cart: {}, storeId: '', cardSaved: false, cardTokenLeftover: false };
  var addButtons = {};
  var money = new Intl.NumberFormat('vi-VN', { style: 'currency', currency: 'VND' });
  var $ = function (id) { return document.getElementById(id); };
  var bridge = window.NanoKernel;

  function call(action, params) {
    if (!bridge) return Promise.reject({ code: -32603, message: 'Open this page inside the NanoKernel host.' });
    return bridge.invoke(action, params);
  }

  /** Plain-language text for the bridge error codes (SDD 4.1). Every message ends with what the user can do next. */
  function explain(err, capability, fallback) {
    switch (err && err.code) {
      case -32001: return capability + ' is not declared by this Mini-App. ' + fallback;
      // A Deny is remembered, so a retry fails without a prompt. Name the way back; it stays true after a reset.
      case -32002: return 'You declined ' + capability.toLowerCase() + '. ' + fallback + ' To allow it, choose Reset permissions in the top bar menu, then try again.';
      // -32003 covers an Android permission denial as well as a disabled or missing sensor, so name both.
      case -32003: return capability + ' could not be used. It may be turned off or not allowed for this app in Android settings. ' + fallback;
      default:
        console.warn('Bridge error', err && err.code, err && err.message);
        return 'Something went wrong. ' + fallback;
    }
  }

  /** Each message goes to the live region next to its control: menu-status, pickup-status, payment-status or status. */
  function setStatus(id, text, tone) {
    var el = $(id);
    el.textContent = text || '';
    el.dataset.tone = tone || '';
  }

  // ---- Cart ---------------------------------------------------------------

  function itemById(id) {
    for (var i = 0; i < MENU.length; i++) if (MENU[i].id === id) return MENU[i];
    return null;
  }

  function total() {
    return Object.keys(state.cart).reduce(function (sum, id) {
      var item = itemById(id);
      return item ? sum + item.price * state.cart[id] : sum;
    }, 0);
  }

  function changeQty(id, delta) {
    var next = Math.max(0, Math.min(MAX_QTY, (state.cart[id] || 0) + delta));
    if (next === 0) delete state.cart[id];
    else state.cart[id] = next;
    renderTicket();
    // The ticket is usually below the fold, so say what changed next to the menu (and to screen readers).
    var name = itemById(id).name;
    setStatus('menu-status', next ? name + ': ' + next + ' in your order.' : name + ' removed from your order.');
  }

  function saveCart() {
    return call('Storage.setItem', { key: CART_KEY, value: JSON.stringify(state.cart) }).catch(function () {});
  }

  function restoreCart() {
    return call('Storage.getItem', { key: CART_KEY }).then(function (res) {
      var saved = res && res.value ? JSON.parse(res.value) : {};
      Object.keys(saved).forEach(function (id) {
        var qty = Number(saved[id]);
        if (itemById(id) && qty > 0 && qty <= MAX_QTY) state.cart[id] = qty;
      });
    }).catch(function () {});
  }

  // ---- Rendering ----------------------------------------------------------

  function el(tag, cls, text) {
    var node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text !== undefined) node.textContent = text;
    return node;
  }

  function renderMenu() {
    var list = $('menu-list');
    MENU.forEach(function (item) {
      var row = el('li', 'menu-row');
      var text = el('div', 'menu-text');
      text.appendChild(el('h3', 'menu-name', item.name));
      text.appendChild(el('p', 'menu-note', item.note));
      var actions = el('div', 'menu-actions');
      var price = el('p', 'menu-price num', money.format(item.price));
      var add = el('button', 'btn', 'Add');
      add.type = 'button';
      add.addEventListener('click', function () { changeQty(item.id, 1); });
      addButtons[item.id] = add;
      actions.appendChild(price);
      actions.appendChild(add);
      row.appendChild(text);
      row.appendChild(actions);
      list.appendChild(row);
    });
  }

  /** The Add button carries the quantity already in the order, so a tap shows its effect where it happened. */
  function renderMenuCounts() {
    MENU.forEach(function (item) {
      var qty = state.cart[item.id] || 0;
      var add = addButtons[item.id];
      add.textContent = qty ? 'Add (' + qty + ')' : 'Add';
      add.setAttribute('aria-label', 'Add ' + item.name + (qty ? ', ' + qty + ' in order' : ''));
      add.disabled = qty >= MAX_QTY;
    });
  }

  function renderTicket() {
    renderMenuCounts();
    var lines = $('ticket-lines');
    lines.textContent = '';
    var ids = Object.keys(state.cart);
    ids.forEach(function (id) {
      var item = itemById(id);
      var row = el('li', 'ticket-line');
      row.appendChild(el('span', 'ticket-name', item.name));
      var qty = el('span', 'qty');
      var minus = el('button', 'btn btn-icon', '\u2212');
      minus.type = 'button';
      minus.setAttribute('aria-label', 'Remove one ' + item.name);
      minus.addEventListener('click', function () { changeQty(id, -1); });
      var plus = el('button', 'btn btn-icon', '+');
      plus.type = 'button';
      plus.setAttribute('aria-label', 'Add one ' + item.name);
      plus.disabled = state.cart[id] >= MAX_QTY;
      plus.addEventListener('click', function () { changeQty(id, 1); });
      qty.appendChild(minus);
      qty.appendChild(el('span', 'qty-value num', String(state.cart[id])));
      qty.appendChild(plus);
      var actions = el('div', 'ticket-actions');
      actions.appendChild(qty);
      actions.appendChild(el('span', 'ticket-price num', money.format(item.price * state.cart[id])));
      row.appendChild(actions);
      lines.appendChild(row);
    });
    $('ticket-empty').hidden = ids.length > 0;
    $('ticket-total').hidden = ids.length === 0;
    $('ticket-total-value').textContent = money.format(total());
    $('checkout').disabled = ids.length === 0 || !state.storeId;
    $('checkout').textContent = !state.storeId && ids.length > 0 ? 'Choose a store to order' : 'Place order';
  }

  function renderStores() {
    var select = $('store-select');
    var none = el('option', '', 'Select a store');
    none.value = '';
    select.appendChild(none);
    STORES.forEach(function (s) {
      var option = el('option', '', s.name);
      option.value = s.id;
      select.appendChild(option);
    });
    select.addEventListener('change', function () { chooseStore(select.value, null); });
  }

  function chooseStore(id, distanceKm) {
    state.storeId = id;
    setStatus('pickup-status', '');
    var store = STORES.filter(function (s) { return s.id === id; })[0];
    $('store-select').value = id;
    $('pickup-value').textContent = store
      ? store.name + (distanceKm === null ? '' : ', ' + distanceKm.toFixed(1) + ' km from you')
      : 'Not chosen';
    renderTicket();
  }

  // ---- Location (scope.location) -------------------------------------------

  function distanceKm(lat1, lon1, lat2, lon2) {
    var rad = Math.PI / 180;
    var dLat = (lat2 - lat1) * rad;
    var dLon = (lon2 - lon1) * rad;
    var a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
      Math.cos(lat1 * rad) * Math.cos(lat2 * rad) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
    return 6371 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
  }

  function locate() {
    var button = $('locate');
    button.disabled = true;
    button.setAttribute('aria-busy', 'true');
    button.textContent = 'Locating\u2026';
    setStatus('pickup-status', '');
    call('Location.getCurrentPosition').then(function (pos) {
      var best = null;
      STORES.forEach(function (s) {
        var d = distanceKm(pos.latitude, pos.longitude, s.lat, s.lon);
        if (!best || d < best.d) best = { s: s, d: d };
      });
      chooseStore(best.s.id, best.d);
    }, function (err) {
      setStatus('pickup-status', explain(err, 'Location', 'Choose a store from the list instead.'), 'error');
    }).then(function () {
      button.disabled = false;
      button.removeAttribute('aria-busy');
      button.textContent = 'Find nearest store';
    });
  }

  // ---- Payment token (scope.storage.secure) --------------------------------

  function saveCard() {
    var button = $('save-card');
    button.disabled = true;
    button.setAttribute('aria-busy', 'true');
    button.textContent = 'Saving\u2026';
    setStatus('payment-status', '');
    // A demo token, never a real card number.
    var token = 'tok_demo_' + Math.random().toString(36).slice(2, 10);
    call('SecureStorage.setItem', { key: CARD_KEY, value: token }).then(function () {
      state.cardSaved = true;
      state.cardTokenLeftover = false;
      return call('Storage.setItem', { key: CARD_FLAG_KEY, value: 'true' });
    }).then(function () {
      renderPayment();
    }, function (err) {
      setStatus('payment-status', explain(err, 'Encrypted storage', 'You can still pay at the counter.'), 'error');
    }).then(function () {
      button.disabled = false;
      button.removeAttribute('aria-busy');
      button.textContent = 'Save demo card';
    });
  }

  function removeCard() {
    var button = $('remove-card');
    button.disabled = true;
    button.setAttribute('aria-busy', 'true');
    button.textContent = 'Removing\u2026';
    setStatus('payment-status', '');
    var tokenError = null;
    // shortcut: SecureStorage.removeItem shares scope.storage.secure with reads/writes, so removal after Reset permissions prompts once.
    Promise.all([
      call('Storage.removeItem', { key: CARD_FLAG_KEY }).catch(function () {}),
      call('SecureStorage.removeItem', { key: CARD_KEY }).catch(function (err) { tokenError = err || {}; })
    ]).then(function () {
      state.cardSaved = false;
      state.cardTokenLeftover = !!tokenError;
      renderPayment();
      if (tokenError) {
        var detail = tokenError.code === -32002
          ? 'Encrypted storage was declined. Choose Reset permissions in the top bar menu, then tap Remove demo card again.'
          : 'Encrypted storage could not be updated. Try Remove demo card again.';
        setStatus('payment-status', 'Switched to pay at the counter; saved card copy could not be removed. ' + detail, 'error');
      } else {
        setStatus('payment-status', 'Demo card removed. You will pay at the counter.');
      }
      button.disabled = false;
      button.removeAttribute('aria-busy');
      button.textContent = 'Remove demo card';
    });
  }

  function renderPayment() {
    $('payment-value').textContent = state.cardSaved ? 'Demo card, encrypted on this device' : 'Pay at the counter';
    $('save-card').hidden = state.cardSaved;
    $('remove-card').hidden = !(state.cardSaved || state.cardTokenLeftover);
  }

  // ---- Checkout -----------------------------------------------------------

  function checkout() {
    var button = $('checkout');
    button.disabled = true;
    button.setAttribute('aria-busy', 'true');
    button.textContent = 'Placing order\u2026';
    setStatus('status', '');
    var store = STORES.filter(function (s) { return s.id === state.storeId; })[0];
    // Read the token back only when paying with it, so launch never prompts for consent.
    var pay = state.cardSaved
      ? call('SecureStorage.getItem', { key: CARD_KEY }).then(function (res) { return res && res.value ? 'the saved demo card' : 'cash at the counter'; })
      : Promise.resolve('cash at the counter');
    pay.then(function (method) {
      var amount = money.format(total());
      state.cart = {};
      return saveCart().then(function () {
        $('done-detail').textContent = amount + ' with ' + method + '. Pick up at ' + store.name + '.';
        $('done').hidden = false;
        document.querySelector('.ticket').hidden = true;
        document.querySelector('.menu').hidden = true;
        call('Navigation.setTitle', { title: 'Order placed' });
        $('done-title').focus();
      });
    }, function (err) {
      setStatus('status', explain(err, 'Encrypted storage', 'Try again, or pay at the counter.'), 'error');
      renderTicket();
    }).then(function () {
      button.removeAttribute('aria-busy');
    });
  }

  function newOrder() {
    $('done').hidden = true;
    document.querySelector('.ticket').hidden = false;
    document.querySelector('.menu').hidden = false;
    ['menu-status', 'pickup-status', 'payment-status', 'status'].forEach(function (id) { setStatus(id, ''); });
    call('Navigation.setTitle', { title: 'Coffee Express' });
    renderTicket();
  }

  // ---- Wiring -------------------------------------------------------------

  function start() {
    renderMenu();
    renderStores();
    $('done-title').tabIndex = -1;
    $('locate').addEventListener('click', locate);
    $('save-card').addEventListener('click', saveCard);
    $('remove-card').addEventListener('click', removeCard);
    $('checkout').addEventListener('click', checkout);
    $('new-order').addEventListener('click', newOrder);
    $('close-app').addEventListener('click', function () { call('Navigation.closeApp'); });

    if (!bridge) {
      setStatus('status', 'Open this page inside the NanoKernel host to order.', 'error');
      renderTicket();
      return;
    }
    // Persist the cart when the host hides or closes the app (SDD 5.2 lifecycle events).
    bridge.on('onAppHide', saveCart);
    bridge.on('onAppTerminate', saveCart);
    // Clear stale permission-denied lines when the host resets this app's cached decisions.
    bridge.on('onPermissionsReset', function () {
      ['pickup-status', 'status'].forEach(function (id) { setStatus(id, ''); });
      setStatus('payment-status', state.cardTokenLeftover ? 'Permissions reset. Tap Remove demo card to delete the saved copy.' : '');
    });
    call('Navigation.setTitle', { title: 'Coffee Express' });
    Promise.all([
      restoreCart(),
      call('Storage.getItem', { key: CARD_FLAG_KEY }).then(function (res) { state.cardSaved = !!res && res.value === 'true'; }, function () {})
    ]).then(function () {
      renderTicket();
      renderPayment();
    });
  }

  start();
})();
