(function () {
  'use strict';
  if (window.__KURT501_RUNNING__) return;
  window.__KURT501_RUNNING__ = true;

  var host = (window.location.hostname || '').toLowerCase();
  var isIG = host === 'instagram.com' || host.slice(-14) === '.instagram.com';
  var isPR = host === 'pr.social' || host.slice(-10) === '.pr.social';
  if (!isIG && !isPR) return;

  var port = null;
  try {
    port = browser.runtime.connectNative('kurt501');
  } catch (e) {
    return;
  }

  function postNative(obj) {
    try {
      if (port) port.postMessage(obj);
    } catch (e) {}
  }

  function readQueryParam(name) {
    try {
      var u = new URL(window.location.href);
      return u.searchParams.get(name) || '';
    } catch (e) {
      return '';
    }
  }

  // ==================== INSTAGRAM SESSION (ISOLÉE PAR CONTEXT_ID) ====================
  if (isIG) {
    var autoFlag = readQueryParam('kurt_auto') === '1';
    if (!autoFlag) {
      // Mode connexion manuelle en plein écran
      var checkLoginLoop = setInterval(function () {
        var path = (window.location.pathname || '').toLowerCase();
        var bodyTxt = ((document.body && document.body.innerText) || '').toLowerCase();
        var loggedIn =
          path.indexOf('/accounts/login') === -1 &&
          !/\b(log in|se connecter|sign up|inscrivez-vous)\b/.test(bodyTxt.slice(0, 350));
        postNative({ type: 'IG_MANUAL_STATUS', loggedIn: loggedIn, url: window.location.href });
      }, 2000);
      window.addEventListener('beforeunload', function () {
        clearInterval(checkLoginLoop);
      });
      return;
    }

    var targetHandle = readQueryParam('handle') || '';
    if (!targetHandle) {
      var seg = (window.location.pathname || '').replace(/^\/+|\/+$/g, '').split('/')[0] || '';
      targetHandle = seg ? '@' + seg : '';
    }
    var targetUsername = targetHandle.replace(/^@/, '');
    var igSent = false;

    function reportIgResult(ok, reason) {
      if (igSent) return;
      igSent = true;
      postNative({
        type: 'IG_FOLLOW_RESULT',
        handle: targetHandle,
        ok: Boolean(ok),
        reason: reason || (ok ? 'followed' : 'failed')
      });
    }

    function getCookie(name) {
      var m = document.cookie.match(new RegExp('(?:^|; )' + name + '=([^;]*)'));
      return m ? decodeURIComponent(m[1]) : '';
    }

    function hasRateLimitText(bt) {
      return (
        bt.indexOf('try again later') !== -1 ||
        bt.indexOf('r\u00e9essayer plus tard') !== -1 ||
        bt.indexOf('reessayer plus tard') !== -1 ||
        bt.indexOf('action blocked') !== -1 ||
        bt.indexOf('action bloqu\u00e9e') !== -1 ||
        bt.indexOf('we restrict certain activity') !== -1 ||
        bt.indexOf('nous restreignons') !== -1 ||
        bt.indexOf('wait a few minutes') !== -1 ||
        bt.indexOf('attendez quelques minutes') !== -1 ||
        bt.indexOf('impossible de suivre') !== -1 ||
        bt.indexOf("couldn't follow") !== -1
      );
    }

    function inspectDomFollowState() {
      var path = (window.location.pathname || '').toLowerCase();
      var bt = ((document.body && document.body.innerText) || '').toLowerCase();
      if (path.indexOf('/accounts/login') !== -1 || path.indexOf('/challenge') !== -1) {
        return 'login_required';
      }
      if (hasRateLimitText(bt)) {
        return 'rate_limit';
      }
      var btns = document.querySelectorAll('header button, main button, [role="button"], button');
      var sawFollow = false;
      var sawFollowing = false;
      for (var i = 0; i < btns.length; i++) {
        var t = (btns[i].innerText || btns[i].textContent || '').trim().toLowerCase().replace(/\u2019/g, "'");
        if (!t || t.length > 32) continue;
        if (t === 'suivi(e)' || t === 'suivi' || t === 'following' || t === 'abonn\u00e9(e)' || t === 'requested' || t === 'demand\u00e9') {
          sawFollowing = true;
          break;
        }
        if (t === 'suivre' || t === 'follow' || t === "s'abonner" || t === 'follow back' || t === 'suivre en retour') {
          sawFollow = true;
        }
      }
      if (sawFollowing) return 'followed';
      if (sawFollow) return 'unfollowed';
      return 'unknown';
    }

    function tryApiFollow(cb) {
      if (!targetUsername) { cb(false, 'no_user'); return; }
      var csrf = getCookie('csrftoken');
      if (!csrf) { cb(false, 'no_csrf'); return; }
      fetch('/api/v1/users/web_profile_info/?username=' + encodeURIComponent(targetUsername), {
        credentials: 'include',
        cache: 'no-store',
        headers: {
          'X-IG-App-ID': '936619743392459',
          'X-Requested-With': 'XMLHttpRequest',
          'Accept': 'application/json'
        }
      })
        .then(function (r) { return r.ok ? r.json() : null; })
        .then(function (j) {
          var u = j && j.data && j.data.user;
          if (!u || !u.id) { cb(false, 'no_profile'); return; }
          if (u.followed_by_viewer || (u.friendship_status && u.friendship_status.following)) {
            cb(true, 'already');
            return;
          }
          fetch('/api/v1/friendships/create/' + u.id + '/', {
            method: 'POST',
            credentials: 'include',
            headers: {
              'Content-Type': 'application/x-www-form-urlencoded',
              'X-CSRFToken': csrf,
              'X-IG-App-ID': '936619743392459',
              'X-Requested-With': 'XMLHttpRequest'
            },
            body: ''
          })
            .then(function (r2) {
              return r2.json().catch(function () { return null; }).then(function (j2) {
                return { okStatus: r2.ok, status: r2.status, json: j2 };
              });
            })
            .then(function (res) {
              var j2 = res.json;
              var rawStr = j2 ? JSON.stringify(j2).toLowerCase() : '';
              if (j2 && (j2.spam || j2.feedback_required || res.status === 429 || hasRateLimitText(rawStr))) {
                cb(false, 'rate_limit');
                return;
              }
              if (res.okStatus && j2 && (j2.status === 'ok' || (j2.friendship_status && (j2.friendship_status.following || j2.friendship_status.outgoing_request)))) {
                // Vérification pendant 2,5 secondes que Instagram n'a pas désabonné automatiquement
                setTimeout(function () {
                  var domCheck = inspectDomFollowState();
                  if (domCheck === 'rate_limit') {
                    cb(false, 'rate_limit');
                    return;
                  }
                  if (domCheck === 'login_required') {
                    cb(false, 'login_required');
                    return;
                  }
                  fetch('/api/v1/users/web_profile_info/?username=' + encodeURIComponent(targetUsername) + '&_t=' + Date.now(), {
                    credentials: 'include',
                    cache: 'no-store',
                    headers: {
                      'X-IG-App-ID': '936619743392459',
                      'X-Requested-With': 'XMLHttpRequest',
                      'Accept': 'application/json'
                    }
                  })
                    .then(function (r3) { return r3.ok ? r3.json() : null; })
                    .then(function (j3) {
                      var u3 = j3 && j3.data && j3.data.user;
                      if (u3) {
                        var stillFollowing = Boolean(
                          u3.followed_by_viewer ||
                          (u3.friendship_status && (u3.friendship_status.following || u3.friendship_status.outgoing_request))
                        );
                        if (stillFollowing) {
                          cb(true, 'api_verified_2_5s');
                        } else {
                          cb(false, 'auto_unfollowed');
                        }
                      } else if (domCheck === 'unfollowed') {
                        cb(false, 'auto_unfollowed');
                      } else {
                        cb(true, 'api');
                      }
                    })
                    .catch(function () {
                      if (domCheck === 'unfollowed') {
                        cb(false, 'auto_unfollowed');
                      } else {
                        cb(true, 'api');
                      }
                    });
                }, 2500);
              } else {
                cb(false, 'api_fallback');
              }
            })
            .catch(function () { cb(false, 'api_error'); });
        })
        .catch(function () { cb(false, 'api_error'); });
    }

    function verifyDomFollowAfterClick() {
      // Vérification intermédiaire à 1,2s (blocage immédiat) puis verdict final à 2,5s
      setTimeout(function () {
        if (igSent) return;
        var mid = inspectDomFollowState();
        if (mid === 'rate_limit' || mid === 'login_required') {
          reportIgResult(false, mid);
        }
      }, 1200);

      setTimeout(function () {
        if (igSent) return;
        var st = inspectDomFollowState();
        if (st === 'followed') {
          reportIgResult(true, 'dom_verified_2_5s');
        } else if (st === 'rate_limit' || st === 'login_required') {
          reportIgResult(false, st);
        } else if (st === 'unfollowed') {
          reportIgResult(false, 'auto_unfollowed');
        } else {
          // Dernière vérif courte si l'UI IG met un peu plus de temps
          setTimeout(function () {
            if (igSent) return;
            var st2 = inspectDomFollowState();
            if (st2 === 'followed') {
              reportIgResult(true, 'dom_verified_late');
            } else if (st2 === 'rate_limit' || st2 === 'login_required') {
              reportIgResult(false, st2);
            } else {
              reportIgResult(false, 'auto_unfollowed');
            }
          }, 800);
        }
      }, 2500);
    }

    var apiTried = false;
    var domClicked = false;
    var tries = 0;
    var igIv = setInterval(function () {
      if (igSent) { clearInterval(igIv); return; }
      tries += 1;
      var path = (window.location.pathname || '').toLowerCase();
      var bt = ((document.body && document.body.innerText) || '').toLowerCase();

      if (path.indexOf('/accounts/login') !== -1 || path.indexOf('/challenge') !== -1) {
        clearInterval(igIv);
        reportIgResult(false, 'login_required');
        return;
      }
      if (bt.indexOf('page introuvable') !== -1 || bt.indexOf("isn't available") !== -1 || bt.indexOf('sorry, this page') !== -1) {
        clearInterval(igIv);
        reportIgResult(false, 'unavailable');
        return;
      }
      if (hasRateLimitText(bt)) {
        clearInterval(igIv);
        reportIgResult(false, 'rate_limit');
        return;
      }

      if (!apiTried && tries >= 2) {
        apiTried = true;
        tryApiFollow(function (ok, why) {
          if (igSent) return;
          if (ok) {
            clearInterval(igIv);
            reportIgResult(true, why || 'api');
          } else if (why === 'auto_unfollowed' || why === 'rate_limit' || why === 'login_required') {
            clearInterval(igIv);
            reportIgResult(false, why);
          }
        });
      }

      if (domClicked) return;

      var btns = document.querySelectorAll('header button, main button, [role="button"], button');
      var followBtn = null;
      var alreadyBtn = null;
      for (var i = 0; i < btns.length; i++) {
        var t = (btns[i].innerText || btns[i].textContent || '').trim().toLowerCase().replace(/\u2019/g, "'");
        if (!t || t.length > 32) continue;
        if (t === 'suivre' || t === 'follow' || t === "s'abonner" || t === 'follow back' || t === 'suivre en retour') {
          followBtn = btns[i];
          break;
        }
        if (t === 'suivi(e)' || t === 'suivi' || t === 'following' || t === 'abonn\u00e9(e)' || t === 'requested' || t === 'demand\u00e9') {
          alreadyBtn = btns[i];
        }
      }

      if (alreadyBtn) {
        clearInterval(igIv);
        reportIgResult(true, 'already');
        return;
      }
      if (followBtn) {
        domClicked = true;
        clearInterval(igIv);
        followBtn.click();
        verifyDomFollowAfterClick();
        return;
      }
      if (tries >= 32) {
        clearInterval(igIv);
        if (/\b(log in|se connecter)\b/.test(bt.slice(0, 400))) {
          reportIgResult(false, 'login_required');
        } else {
          reportIgResult(false, 'not_found');
        }
      }
    }, 350);
    return;
  }

  // ==================== PR.SOCIAL SESSION ====================
  var bot = {
    running: false,
    paused: false,
    phase: 'idle',
    phaseLabel: 'Prêt',
    remMs: 0,
    totMs: 0,
    handle: null,
    done: 0,
    fail: 0,
    earned: 0,
    cycleDone: 0,
    noTaskCount: 0,
    triTries: 0,
    waitingIgHandle: null,
    waitingIgCallback: null,
    seen: {},
    blacklist: {},
    config: {
      batchLimit: 0,
      cycleEvery: 10,
      cycleBreakMinutes: 13,
      openDelayMs: 900,
      startDelayMs: 900,
      linkDelayMs: 3200,
      followDelayMs: 4200,
      verifyDelayMs: 3800,
      cooldownDelayMs: 2800
    }
  };

  function detectAccountHandle() {
    var txt = (document.body && document.body.innerText) || '';
    var m = txt.match(/t[aâ]ches?\s*[·•]\s*(@[a-zA-Z0-9._]+)/i);
    if (m) return m[1];
    var m2 = txt.match(/\d+\s*t[aâ]ches?\s*[·•]\s*(@[a-zA-Z0-9._]+)/i);
    return m2 ? m2[1] : '';
  }

  function detectBalance() {
    var txt = (document.body && document.body.innerText) || '';
    var nav = document.querySelector('nav, header, [class*="nav"], [class*="balance"], [class*="solde"]');
    var scope = (nav && nav.innerText) || txt.slice(0, 900);
    var m = scope.match(/\$\s*([0-9]+\.[0-9]{2,4})/);
    return m ? '$' + m[1] : '';
  }

  function detectPrLoginRequired() {
    var path = (window.location.pathname || '').toLowerCase();
    if (/login|signin|sign-in|register|auth/.test(path)) return true;
    return Boolean(document.querySelector('input[type="password"]'));
  }

  function emitState() {
    var needLogin = detectPrLoginRequired();
    var phaseText = needLogin ? 'Connexion PR requise (⛶ Ouvrir)' : bot.phaseLabel;
    postNative({
      type: 'PR_STATE',
      url: window.location.href,
      accountHandle: detectAccountHandle(),
      balanceText: detectBalance(),
      loginRequired: needLogin,
      running: bot.running,
      paused: bot.paused,
      phase: bot.phase,
      phaseLabel: phaseText,
      remMs: bot.remMs,
      totMs: bot.totMs,
      currentHandle: bot.handle || '',
      done: bot.done,
      fail: bot.fail,
      earned: bot.earned,
      cycleDone: bot.cycleDone,
      cycleEvery: bot.config.cycleEvery
    });
  }

  function scanTasks() {
    var list = [];
    var used = {};
    var root = document.body || document.documentElement;
    if (!root) return list;
    var wk = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null);
    var tn;
    while ((tn = wk.nextNode())) {
      var val = (tn.nodeValue || '').trim();
      if (!val || val.length > 65) continue;
      if (!/abonnement sur instagram|follow on instagram/i.test(val)) continue;
      var card = tn.parentElement;
      for (var d = 0; d < 8 && card && card !== document.body; d++) {
        var txt = (card.innerText || card.textContent || '').trim();
        var mt = txt.match(/abonnement sur instagram|follow on instagram/gi);
        if (mt && mt.length > 1) break;
        var hm = txt.match(/@[a-zA-Z0-9._]+/);
        var pm = txt.match(/\$\s*([0-9]+\.[0-9]+)/);
        if (hm && pm && txt.length < 380) {
          var h = hm[0];
          if (!used[h]) {
            used[h] = true;
            list.push({
              handle: h,
              reward: parseFloat(pm[1]) || 0.0019,
              profileUrl: 'https://www.instagram.com/' + h.replace('@', '') + '/',
              el: card
            });
          }
          break;
        }
        card = card.parentElement;
      }
    }
    return list;
  }

  function findModal() {
    var ds = document.querySelectorAll('[role="dialog"],.modal,[class*="modal"],[class*="drawer"],[class*="sheet"],div.fixed,section.fixed');
    for (var i = 0; i < ds.length; i++) {
      var t = ds[i].innerText || '';
      if (/commencer|start|v[eé]rifier mon abonnement|confirmez votre abonnement|lien ne fonctionne|annuler/i.test(t)) {
        return ds[i];
      }
    }
    return document.body;
  }

  function findBtn(root, rx) {
    var sc = root && root !== document.body ? [root, document.body] : [document.body];
    for (var s = 0; s < sc.length; s++) {
      if (!sc[s]) continue;
      var bs = sc[s].querySelectorAll('button,a[role="button"],a[href*="instagram.com"]');
      for (var i = 0; i < bs.length; i++) {
        var t = (bs[i].innerText || bs[i].textContent || '').trim();
        if (!t || t.length > 55) continue;
        if (rx.test(t)) return bs[i];
      }
    }
    return null;
  }

  function cancelPrTaskModal() {
    var r = findModal();
    if (!r) return;
    var cb = findBtn(r, /^(annuler|cancel|annuler la t[aâ]che|cancel task|passer|skip|fermer|close)$/i);
    if (cb) { cb.click(); return; }
    closeModal();
  }

  function closeModal() {
    var r = findModal();
    if (!r) return;
    var cb = findBtn(r, /^(annuler|cancel|fermer|close)$/i);
    if (cb) { cb.click(); return; }
    var bs = r.querySelectorAll('button');
    for (var i = 0; i < bs.length; i++) {
      var t = (bs[i].innerText || '').trim();
      var ar = (bs[i].getAttribute('aria-label') || '').toLowerCase();
      if (t === '\u00d7' || t === '\u2715' || ar.indexOf('close') !== -1 || ar.indexOf('fermer') !== -1 || (bs[i].querySelector('svg') && t === '')) {
        bs[i].click();
        break;
      }
    }
  }

  function findIgLink() {
    var m = findModal();
    var l = m ? m.querySelector('a[href*="instagram.com"]') : null;
    if (l && l.href) return l.href;
    var all = document.querySelectorAll('a[href*="instagram.com"]');
    for (var i = 0; i < all.length; i++) {
      if (all[i].href) return all[i].href;
    }
    return null;
  }

  function nextPg() {
    var bs = document.querySelectorAll('button,a');
    for (var i = 0; i < bs.length; i++) {
      if (bs[i].disabled) continue;
      var ar = (bs[i].getAttribute('aria-label') || '').toLowerCase();
      var t = (bs[i].innerText || '').trim();
      if (ar.indexOf('next') !== -1 || ar.indexOf('suivant') !== -1 || t === '>' || t === '\u203a') {
        bs[i].click();
        return true;
      }
    }
    return false;
  }

  function tryCycleTriOrRefresh() {
    // Clique sur le bouton / sélecteur de Tri ou Onglet Tâches pour rafraîchir la liste
    var btns = document.querySelectorAll('button, [role="button"], select');
    for (var i = 0; i < btns.length; i++) {
      var txt = (btns[i].innerText || btns[i].textContent || '').trim();
      if (/^tri\b|sort\b|actualiser|refresh/i.test(txt)) {
        try { btns[i].click(); } catch (e) {}
        return true;
      }
    }
    var navBtns = document.querySelectorAll('a[href*="/tasks"], button');
    for (var j = 0; j < navBtns.length; j++) {
      var nt = (navBtns[j].innerText || '').trim();
      if (/^t[aâ]ches$/i.test(nt)) {
        try { navBtns[j].click(); } catch (e) {}
        return true;
      }
    }
    return false;
  }

  var activeCdIv = null;
  function cd(ph, lb, ms, nx) {
    if (activeCdIv) { clearInterval(activeCdIv); activeCdIv = null; }
    bot.phase = ph;
    bot.phaseLabel = lb;
    bot.totMs = ms;
    var t0 = Date.now();
    var lt = t0;
    activeCdIv = setInterval(function () {
      var nw = Date.now();
      if (!bot.running) { clearInterval(activeCdIv); activeCdIv = null; return; }
      if (bot.paused) { t0 += (nw - lt); lt = nw; return; }
      lt = nw;
      bot.remMs = Math.max(0, ms - (nw - t0));
      emitState();
      if (bot.remMs <= 0) {
        clearInterval(activeCdIv);
        activeCdIv = null;
        nx();
      }
    }, 250);
  }

  function step() {
    if (!bot.running) return;
    if (bot.paused) { emitState(); return; }

    if (bot.config.batchLimit > 0 && bot.done >= bot.config.batchLimit) {
      bot.running = false;
      bot.phase = 'idle';
      bot.phaseLabel = 'Terminé (' + bot.done + '/' + bot.config.batchLimit + ')';
      bot.handle = null;
      emitState();
      return;
    }

    if (window.location.pathname.indexOf('/tasks') === -1) {
      bot.phaseLabel = 'Ouverture /tasks...';
      emitState();
      window.location.href = 'https://pr.social/tasks';
      return;
    }

    // Détection automatique popup cassée ("Le lien ne fonctionne...")
    var mModal = findModal();
    var mTxt = (mModal && mModal.innerText) || '';
    if (/lien ne fonctionne|link doesn.?t work|expir[eé]|indisponible/i.test(mTxt)) {
      if (bot.handle) bot.blacklist[bot.handle] = Date.now();
      closeModal();
      bot.fail += 1;
      bot.handle = null;
      cd('cooldown', 'Lien cassé ignoré', 1200, step);
      return;
    }

    var tasks = scanTasks();
    var tk = null;
    var now = Date.now();
    for (var i = 0; i < tasks.length; i++) {
      var h = tasks[i].handle;
      if (bot.blacklist[h] && now - bot.blacklist[h] < 1800000) continue;
      if (!bot.seen[h]) { tk = tasks[i]; break; }
    }

    if (!tk) {
      if (tasks.length > 0 && nextPg()) {
        bot.phaseLabel = 'Page suivante...';
        cd('cooldown', 'Page suivante...', 2200, step);
        return;
      }
      bot.noTaskCount += 1;
      if (tasks.length > 0) bot.seen = {};
      if (bot.noTaskCount % 3 === 0) {
        bot.triTries += 1;
        tryCycleTriOrRefresh();
        if (bot.noTaskCount >= 9) {
          bot.noTaskCount = 0;
          bot.phaseLabel = 'Actualisation page...';
          emitState();
          setTimeout(function () { window.location.reload(); }, 600);
          return;
        }
        cd('cooldown', 'Tri Abonnement IG : 3s', 3200, step);
      } else {
        cd('cooldown', 'Aucun IG (' + bot.noTaskCount + '/3) : 3s', 3000, step);
      }
      return;
    }

    bot.noTaskCount = 0;
    bot.handle = tk.handle;
    bot.seen[tk.handle] = true;

    cd('opening', 'Ouverture ' + tk.handle, bot.config.openDelayMs, function () {
      if (tk.el.scrollIntoView) tk.el.scrollIntoView({ behavior: 'smooth', block: 'center' });
      if (typeof tk.el.click === 'function') tk.el.click();

      cd('starting', 'Clic Commencer', bot.config.startDelayMs, function () {
        var tr = 0;
        var ws = setInterval(function () {
          if (!bot.running) { clearInterval(ws); return; }
          if (bot.paused) return;
          tr += 1;
          var sb = findBtn(findModal(), /\b(commencer|start)\b/i);
          if (sb && !sb.disabled && !/dans\s*\d+\s*s/i.test(sb.innerText || '')) {
            clearInterval(ws);
            sb.click();

            cd('fetching_link', 'Lecture lien IG', bot.config.linkDelayMs, function () {
              var iu = findIgLink() || tk.profileUrl;
              var base = (iu && iu.indexOf('instagram.com') !== -1) ? iu : tk.profileUrl;
              base = base.split('#')[0].replace(/^http:\/\//i, 'https://').replace(/^https:\/\/instagram\.com/i, 'https://www.instagram.com');
              var sep = base.indexOf('?') === -1 ? '?' : '&';
              var targetUrl = base + sep + 'kurt_auto=1&handle=' + encodeURIComponent(tk.handle);

              bot.phase = 'following';
              bot.phaseLabel = 'Suivi IG (' + tk.handle + ')...';
              bot.totMs = 15000;
              bot.remMs = 15000;
              emitState();

              bot.waitingIgHandle = tk.handle;
              bot.waitingIgCallback = function (ok, reason) {
                bot.waitingIgHandle = null;
                bot.waitingIgCallback = null;
                if (!bot.running) return;

                if (!ok && reason === 'login_required') {
                  bot.paused = true;
                  bot.phase = 'paused';
                  bot.phaseLabel = 'IG déconnecté (ouvrir ⛶)';
                  closeModal();
                  emitState();
                  return;
                }
                if (!ok && (reason === 'rate_limit' || reason === 'auto_unfollowed')) {
                  bot.blacklist[tk.handle] = Date.now();
                  bot.fail += 1;
                  bot.handle = null;
                  cancelPrTaskModal();
                  if (activeCdIv) { clearInterval(activeCdIv); activeCdIv = null; }
                  bot.running = false;
                  bot.paused = true;
                  bot.phase = 'cooldown_24h';
                  bot.phaseLabel = reason === 'auto_unfollowed'
                    ? 'Désabonnement auto IG → Pause 24h'
                    : 'Limite IG → Pause 24h';
                  bot.totMs = 86400000;
                  bot.remMs = 86400000;
                  emitState();
                  return;
                }
                if (!ok && reason === 'unavailable') {
                  bot.blacklist[tk.handle] = Date.now();
                  bot.fail += 1;
                  closeModal();
                  bot.handle = null;
                  cd('cooldown', 'Profil introuvable', 1200, step);
                  return;
                }

                cd('verifying', 'Vérification PR', bot.config.verifyDelayMs, function () {
                  var vb = findBtn(findModal(), /v[eé]rifier(\s+mon\s+abonnement)?|verify/i);
                  if (vb && ok) {
                    vb.click();
                    bot.done += 1;
                    bot.cycleDone += 1;
                    bot.earned = Number((bot.earned + tk.reward).toFixed(4));
                  } else {
                    if (tk.handle) bot.blacklist[tk.handle] = Date.now();
                    bot.fail += 1;
                  }
                  emitState();
                  setTimeout(function () {
                    closeModal();
                    bot.handle = null;
                    emitState();
                    if (!bot.running) return;
                    if (bot.config.batchLimit > 0 && bot.done >= bot.config.batchLimit) { step(); return; }
                    if (bot.config.cycleEvery > 0 && bot.cycleDone >= bot.config.cycleEvery) {
                      var mn = Math.max(1, bot.config.cycleBreakMinutes);
                      cd('cycle_break', 'Pause anti-ban ' + mn + 'm', mn * 60000, function () {
                        bot.cycleDone = 0;
                        bot.seen = {};
                        step();
                      });
                    } else {
                      cd('cooldown', 'Pause suivante', bot.config.cooldownDelayMs, step);
                    }
                  }, 1500);
                });
              };

              postNative({
                type: 'OPEN_IG_FOLLOW',
                handle: tk.handle,
                url: targetUrl
              });
            });
          } else if (tr >= 24) {
            clearInterval(ws);
            closeModal();
            bot.fail += 1;
            bot.handle = null;
            cd('cooldown', 'Délai modale dépassé', 1200, step);
          }
        }, 450);
      });
    });
  }

  port.onMessage.addListener(function (msg) {
    if (!msg || typeof msg !== 'object') return;
    if (msg.config && typeof msg.config === 'object') {
      for (var k in msg.config) {
        if (Object.prototype.hasOwnProperty.call(msg.config, k)) {
          bot.config[k] = msg.config[k];
        }
      }
    }
    if (msg.type === 'SYNC_STATE') {
      if (typeof msg.done === 'number') bot.done = msg.done;
      if (typeof msg.fail === 'number') bot.fail = msg.fail;
      if (typeof msg.earned === 'number') bot.earned = msg.earned;
      if (typeof msg.cycleDone === 'number') bot.cycleDone = msg.cycleDone;
      if (msg.running && !bot.running) {
        bot.running = true;
        bot.paused = Boolean(msg.paused);
        step();
      } else if (!msg.running && bot.running) {
        bot.running = false;
        bot.paused = false;
      }
      emitState();
    } else if (msg.type === 'CMD') {
      if (msg.command === 'start') {
        if (!bot.running) {
          bot.running = true;
          bot.paused = false;
          emitState();
          step();
        } else if (bot.paused) {
          bot.paused = false;
          emitState();
        }
      } else if (msg.command === 'pause') {
        if (bot.running) {
          bot.paused = true;
          emitState();
        }
      } else if (msg.command === 'stop') {
        bot.running = false;
        bot.paused = false;
        bot.phase = 'idle';
        bot.phaseLabel = 'Arrêté';
        bot.remMs = 0;
        bot.totMs = 0;
        bot.handle = null;
        if (activeCdIv) { clearInterval(activeCdIv); activeCdIv = null; }
        emitState();
      }
    } else if (msg.type === 'IG_FOLLOW_DONE') {
      if (typeof bot.waitingIgCallback === 'function') {
        bot.waitingIgCallback(Boolean(msg.ok), msg.reason || '');
      }
    }
  });

  emitState();
  var hbIv = setInterval(emitState, 1400);
  window.addEventListener('beforeunload', function () {
    clearInterval(hbIv);
    if (activeCdIv) clearInterval(activeCdIv);
  });
})();
