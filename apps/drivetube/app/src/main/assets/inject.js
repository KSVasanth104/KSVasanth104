/*
 * DriveTube page script. Runs at document start on every page.
 *  1. Keeps media playing when the app is in the background or the screen is off.
 *  2. Removes and skips YouTube ads, hides ad slots on YouTube and other sites.
 *  3. Reports the player state to the app (for the notification, car display and steering-wheel buttons).
 *  4. Exposes window.__dt so the app can play / pause / skip.
 */
(function () {
  'use strict';
  if (window.__dtInjected) return;
  window.__dtInjected = true;

  var host = location.hostname;
  var isYT = /(^|\.)youtube\.com$/.test(host) || /(^|\.)youtube-nocookie\.com$/.test(host);
  var isTop = window.top === window;

  // ---------- 1. Background playback ----------
  function constGetter(obj, prop, value) {
    try { Object.defineProperty(obj, prop, { get: function () { return value; }, configurable: true }); } catch (e) {}
  }
  constGetter(document, 'hidden', false);
  constGetter(document, 'webkitHidden', false);
  constGetter(document, 'visibilityState', 'visible');
  constGetter(document, 'webkitVisibilityState', 'visible');
  try { document.hasFocus = function () { return true; }; } catch (e) {}

  var swallow = function (e) {
    if (e.target === window || e.target === document) e.stopImmediatePropagation();
  };
  ['visibilitychange', 'webkitvisibilitychange', 'blur', 'pagehide', 'freeze'].forEach(function (t) {
    window.addEventListener(t, swallow, true);
    document.addEventListener(t, swallow, true);
  });

  // Remember the page's own media-session handlers so car buttons can call "next track" etc.
  var handlers = {};
  try {
    if (navigator.mediaSession && navigator.mediaSession.setActionHandler) {
      var origSet = navigator.mediaSession.setActionHandler.bind(navigator.mediaSession);
      navigator.mediaSession.setActionHandler = function (action, handler) {
        handlers[action] = handler;
        try { return origSet(action, handler); } catch (e) {}
      };
    }
  } catch (e) {}

  // ---------- 2a. Strip ads from YouTube player data ----------
  if (isYT) {
    var AD_KEYS = ['adPlacements', 'adSlots', 'playerAds'];
    var strip = function (o) {
      if (!o || typeof o !== 'object') return o;
      for (var i = 0; i < AD_KEYS.length; i++) {
        if (Object.prototype.hasOwnProperty.call(o, AD_KEYS[i])) delete o[AD_KEYS[i]];
      }
      if (o.playerResponse && typeof o.playerResponse === 'object') {
        for (var j = 0; j < AD_KEYS.length; j++) delete o.playerResponse[AD_KEYS[j]];
      }
      return o;
    };
    var origParse = JSON.parse;
    JSON.parse = function () {
      var r = origParse.apply(this, arguments);
      try { strip(r); } catch (e) {}
      return r;
    };
    try {
      var origJson = Response.prototype.json;
      Response.prototype.json = function () {
        return origJson.apply(this, arguments).then(function (r) {
          try { strip(r); } catch (e) {}
          return r;
        });
      };
    } catch (e) {}
    var ipr;
    try {
      Object.defineProperty(window, 'ytInitialPlayerResponse', {
        configurable: true,
        get: function () { return ipr; },
        set: function (v) { ipr = strip(v); }
      });
    } catch (e) {}
  }

  // ---------- 2b. Hide ad slots ----------
  var CSS =
    'ytd-ad-slot-renderer, ytd-in-feed-ad-layout-renderer, ytd-promoted-sparkles-web-renderer,' +
    'ytd-display-ad-renderer, ytd-banner-promo-renderer, ytd-statement-banner-renderer,' +
    'ytd-player-legacy-desktop-watch-ads-renderer, ytd-merch-shelf-renderer, ytd-enforcement-message-view-model,' +
    '#masthead-ad, #player-ads, .ytp-ad-overlay-container, .ytp-ad-image-overlay, .ytp-ad-text-overlay,' +
    'ytm-promoted-sparkles-web-renderer, ytm-promoted-sparkles-text-search-renderer, ytm-companion-ad-renderer,' +
    'ytm-ad-slot-renderer, ad-slot-renderer, ytm-statement-banner-renderer, ytm-promoted-video-renderer,' +
    'ytm-paid-content-overlay-renderer, ins.adsbygoogle, div[id^="div-gpt-ad"], iframe[id^="google_ads_iframe"],' +
    'iframe[src*="doubleclick.net"], iframe[src*="googlesyndication.com"]' +
    '{ display: none !important; }\n' +
    // :has() rules are separate so an older WebView only drops these lines.
    'ytm-rich-item-renderer:has(ad-slot-renderer), ytm-rich-item-renderer:has(ytm-ad-slot-renderer),' +
    'ytd-rich-item-renderer:has(ytd-ad-slot-renderer) { display: none !important; }\n' +
    'tp-yt-paper-dialog:has(ytd-enforcement-message-view-model) { display: none !important; }\n';

  function addStyle() {
    var root = document.head || document.documentElement;
    if (!root) return false;
    var s = document.createElement('style');
    s.id = '__dt_style';
    s.textContent = CSS;
    root.appendChild(s);
    return true;
  }
  if (!addStyle()) document.addEventListener('DOMContentLoaded', addStyle);

  // ---------- 2c. Skip video ads that still get through ----------
  var SKIP =
    '.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button, .ytp-ad-skip-button-slot button,' +
    '.ytp-ad-overlay-close-button, button[class*="skip-ad"], button[id^="skip-button"]';

  function mainVideo() {
    var v = document.querySelector('#movie_player video, .html5-video-player video, #player video');
    if (v) return v;
    var vids = document.getElementsByTagName('video');
    for (var i = 0; i < vids.length; i++) if (!vids[i].paused) return vids[i];
    return vids.length ? vids[0] : null;
  }

  function adShowing() {
    if (!isYT) return false;
    var p = document.querySelector('.html5-video-player, #movie_player');
    return !!(p && (p.classList.contains('ad-showing') || p.classList.contains('ad-interrupting')));
  }

  function clickAll(sel) {
    var els = document.querySelectorAll(sel);
    for (var i = 0; i < els.length; i++) { try { els[i].click(); } catch (e) {} }
    return els.length > 0;
  }

  function clickFirst(sels) {
    for (var i = 0; i < sels.length; i++) {
      var el = document.querySelector(sels[i]);
      if (el) { try { el.click(); return true; } catch (e) {} }
    }
    return false;
  }

  var adState = null;
  function handleAds(v) {
    if (!isYT) return;
    if (adShowing()) {
      if (v) {
        if (!adState) adState = { muted: v.muted, rate: v.playbackRate || 1 };
        v.muted = true;
        try { v.playbackRate = 16; } catch (e) {}
        if (isFinite(v.duration) && v.duration > 0 && v.currentTime < v.duration - 0.3) {
          try { v.currentTime = v.duration - 0.1; } catch (e) {}
        }
      }
      clickAll(SKIP);
    } else {
      if (adState && v) {
        v.muted = adState.muted;
        try { v.playbackRate = adState.rate; } catch (e) {}
        adState = null;
      }
      clickAll('.ytp-ad-overlay-close-button');
    }
  }

  // ---------- 3. Report state to the app ----------
  var lastKey = '';
  var lastAt = 0;
  function cleanTitle(t) {
    return (t || '').replace(/^\(\d+\)\s*/, '').replace(/\s*-\s*YouTube( Music)?\s*$/, '').trim();
  }
  function report(force) {
    if (!isTop || !window.DriveTubeAndroid) return;
    var v = mainVideo();
    var md = null;
    try { md = navigator.mediaSession && navigator.mediaSession.metadata; } catch (e) {}
    var art = null;
    try { if (md && md.artwork && md.artwork.length) art = md.artwork[md.artwork.length - 1].src; } catch (e) {}
    var st = {
      playing: !!(v && !v.paused && !v.ended),
      hasMedia: !!v,
      title: (md && md.title) || cleanTitle(document.title),
      artist: (md && md.artist) || '',
      position: v ? (v.currentTime || 0) : 0,
      duration: v && isFinite(v.duration) ? v.duration : 0,
      isAd: adShowing(),
      artwork: art,
      url: location.href
    };
    var key = [st.playing, st.hasMedia, st.title, st.artist, st.isAd, st.url, st.artwork].join('|');
    var now = Date.now();
    if (force || key !== lastKey || now - lastAt > 4000) {
      lastKey = key;
      lastAt = now;
      try { window.DriveTubeAndroid.onState(JSON.stringify(st)); } catch (e) {}
    }
  }

  // ---------- 2d. Lower video quality to save data ----------
  var wantQuality = null;
  try { wantQuality = window.DriveTubeAndroid ? window.DriveTubeAndroid.videoQuality() : null; } catch (e) {}
  var qualityUrl = null;
  var qualityTries = 0;
  var qualityChecks = 0;
  function applyQuality() {
    // Re-check every 10 s: drops to 144p when the signal gets weak, back up when it recovers.
    if (++qualityChecks % 20 === 0) {
      try {
        var q = window.DriveTubeAndroid ? window.DriveTubeAndroid.videoQuality() : wantQuality;
        if (q !== wantQuality) { wantQuality = q; qualityTries = 0; }
      } catch (e) {}
    }
    if (!isYT || !isTop || !wantQuality || wantQuality === 'auto') return;
    if (qualityUrl !== location.href) { qualityUrl = location.href; qualityTries = 0; }
    if (qualityTries > 20 || adShowing()) return;
    var p = document.getElementById('movie_player');
    if (!p || typeof p.setPlaybackQualityRange !== 'function') return;
    try {
      if (typeof p.getPlaybackQuality === 'function' && p.getPlaybackQuality() === wantQuality) { qualityTries = 99; return; }
      qualityTries++;
      p.setPlaybackQualityRange(wantQuality, wantQuality);
      if (typeof p.setPlaybackQuality === 'function') p.setPlaybackQuality(wantQuality);
    } catch (e) {}
  }

  function tick() {
    try {
      handleAds(mainVideo());
      applyQuality();
      // Stops YouTube's "Video paused. Continue watching?" prompt.
      if (isYT) window._lact = Date.now();
      report(false);
    } catch (e) {}
  }
  setInterval(tick, 500);
  ['play', 'playing', 'pause', 'ended'].forEach(function (t) {
    document.addEventListener(t, function () { setTimeout(function () { report(true); }, 0); }, true);
  });

  // ---------- 4. Commands from the app ----------
  function playVideo(v) {
    try {
      var p = v.play();
      if (p && p.catch) p.catch(function () {
        clickFirst(['.ytp-large-play-button', 'button[aria-label="Play"]', 'button[aria-label^="Play"]']);
      });
    } catch (e) {}
  }

  window.__dt = {
    play: function () {
      var v = mainVideo();
      if (v) { playVideo(v); return; }
      if (handlers.play) { try { handlers.play({ action: 'play' }); return; } catch (e) {} }
      clickFirst(['.ytp-large-play-button', 'button[aria-label="Play"]', '#play-pause-button']);
    },
    pause: function () {
      var v = mainVideo();
      if (v) { v.pause(); return; }
      if (handlers.pause) { try { handlers.pause({ action: 'pause' }); } catch (e) {} }
    },
    next: function () {
      if (handlers.nexttrack) { try { handlers.nexttrack({ action: 'nexttrack' }); return; } catch (e) {} }
      if (clickFirst(['.ytp-next-button', 'button[aria-label="Next video"]', 'button[aria-label="Next"]',
                      '.next-button', 'tp-yt-paper-icon-button.next-button'])) return;
      var v = mainVideo();
      if (v && isFinite(v.duration)) v.currentTime = v.duration;
    },
    previous: function () {
      var v = mainVideo();
      if (v && v.currentTime > 5) { v.currentTime = 0; return; }
      if (handlers.previoustrack) { try { handlers.previoustrack({ action: 'previoustrack' }); return; } catch (e) {} }
      if (clickFirst(['.ytp-prev-button', 'button[aria-label="Previous video"]', 'button[aria-label="Previous"]',
                      '.previous-button', 'tp-yt-paper-icon-button.previous-button'])) return;
      if (v) v.currentTime = 0;
    },
    seekTo: function (s) {
      var v = mainVideo();
      if (v && isFinite(s)) v.currentTime = s;
    },
    autoplay: function () {
      var v = mainVideo();
      if (!v) {
        clickFirst(['.ytp-large-play-button', 'button[aria-label="Play"]', '#play-pause-button']);
        return;
      }
      if (v.paused) { v.muted = false; playVideo(v); }
      clickFirst(['.ytp-unmute', 'button[aria-label="Unmute"]']);
      report(true);
    }
  };
})();
