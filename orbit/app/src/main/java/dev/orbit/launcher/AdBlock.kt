package dev.orbit.launcher

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Network ad blocker for Orbit Browser: requests to known ad/tracker hosts are
 * answered with an empty response. The host list is a small built-in set plus
 * Peter Lowe's list (pgl.yoyo.org), downloaded once a week.
 *
 * This is not uBlock Origin: it blocks whole hosts, not page elements. YouTube's
 * own video ads are handled separately by [YouTubeAds].
 */
object AdBlock {
    private const val TAG = "OrbitAdBlock"
    private const val LIST_URL =
        "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=nohtml&showintro=0&mimetype=plaintext"
    private const val MAX_AGE_MS = 7L * 24 * 3600 * 1000

    private val SEED = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
        "googletagmanager.com", "googletagservices.com", "adservice.google.com", "adnxs.com",
        "taboola.com", "outbrain.com", "criteo.com", "criteo.net", "amazon-adsystem.com",
        "scorecardresearch.com", "moatads.com", "pubmatic.com", "rubiconproject.com", "openx.net",
        "casalemedia.com", "adsrvr.org", "quantserve.com", "popads.net", "propellerads.com",
        "exoclick.com", "media.net", "smartadserver.com", "advertising.com", "hotjar.com",
        "adcolony.com", "applovin.com", "unityads.unity3d.com", "inmobi.com", "mgid.com",
        "revcontent.com", "zedo.com", "yieldmo.com", "teads.tv", "33across.com", "sharethrough.com",
    )

    /** Ad endpoints on YouTube's own hosts (blocked by path). */
    private val YT_PATHS = listOf("/pagead/", "/api/stats/ads", "/ptracking", "/get_midroll_info")

    @Volatile private var hosts: Set<String> = SEED
    @Volatile var count = SEED.size
        private set

    fun init(ctx: Context) {
        val file = File(ctx.filesDir, "adhosts.txt")
        thread(name = "adblock-init", isDaemon = true) {
            if (file.exists()) load(file)
            if (!file.exists() || System.currentTimeMillis() - file.lastModified() > MAX_AGE_MS) {
                try {
                    download(file)
                    load(file)
                } catch (e: Exception) {
                    Log.w(TAG, "List download failed: ${e.message}")
                }
            }
        }
    }

    private fun load(file: File) {
        val set = HashSet<String>(SEED)
        file.forEachLine { line ->
            val h = line.trim().lowercase()
            if (h.isNotEmpty() && !h.startsWith("#") && h.contains('.') && !h.contains(' ')) set += h
        }
        hosts = set
        count = set.size
        Log.i(TAG, "Blocking ${set.size} hosts")
    }

    private fun download(file: File) {
        val c = URL(LIST_URL).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            val text = c.inputStream.bufferedReader().readText()
            if (text.lines().count { it.contains('.') } < 500) throw IllegalStateException("List looks wrong")
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            tmp.renameTo(file)
        } finally {
            c.disconnect()
        }
    }

    fun blocked(uri: Uri): Boolean {
        var host = uri.host?.lowercase() ?: return false
        if (host.endsWith("youtube.com") || host.endsWith("googlevideo.com")) {
            val p = uri.path ?: ""
            return YT_PATHS.any { p.startsWith(it) }
        }
        val set = hosts
        while (true) {
            if (host in set) return true
            val dot = host.indexOf('.')
            if (dot < 0 || host.indexOf('.', dot + 1) < 0) return false   // stop at "example.com"
            host = host.substring(dot + 1)
        }
    }
}

/**
 * Script run at the start of every YouTube page (www, m. and the TV layout).
 * It removes the ad fields from YouTube's player data before the player reads
 * them, hides ad boxes, and skips any video ad that still gets through.
 * YouTube changes often; if ads come back, this is the place to update.
 */
object YouTubeAds {
    val ORIGINS = setOf("https://www.youtube.com", "https://m.youtube.com", "https://youtube.com", "https://music.youtube.com")

    const val SCRIPT = """
(function(){
  if (window.__orbitYT) return; window.__orbitYT = true;
  // Ad fields in the player data, and ad blocks in page data (home masthead, feed ads, promos).
  var KEYS = /^(adPlacements|adSlots|playerAds|adBreakHeartbeatParams|adBreakParams|adSlotRenderer|tvMastheadRenderer|mastheadAdRenderer|promotedSparklesWebRenderer|promotedVideoRenderer|compactPromotedVideoRenderer|bannerPromoRenderer|statementBannerRenderer|displayAdRenderer|inFeedAdLayoutRenderer|primetimePromoRenderer|adActionInterstitialRenderer|actionCompanionAdRenderer)$/;
  var SUSPECT = /(^ad[A-Z]|[a-z]Ad[A-Z]|Masthead|Promo|Sponsor)/;
  var seen = {}, removed = 0;
  function walk(o, depth){
    if (!o || typeof o !== 'object' || depth > 40) return;
    if (Array.isArray(o)) {
      for (var i = o.length - 1; i >= 0; i--) {
        var it = o[i];
        if (it && typeof it === 'object' && !Array.isArray(it)) {
          var ks = Object.keys(it);
          // A list item that is only an ad block: remove the whole item.
          if (ks.length && ks.every(function(k){ return KEYS.test(k) || k === 'trackingParams'; }) && ks.some(function(k){ return KEYS.test(k); })) {
            o.splice(i, 1); removed++; continue;
          }
        }
        walk(it, depth + 1);
      }
      return;
    }
    for (var k in o) {
      if (KEYS.test(k)) { delete o[k]; removed++; continue; }
      if (SUSPECT.test(k) && !seen[k]) { seen[k] = 1; console.log('OrbitYT: unknown ad-like field ' + k); }
      walk(o[k], depth + 1);
    }
  }
  function prune(o){
    try {
      if (o && typeof o === 'object') {
        var before = removed;
        walk(o, 0);
        if (removed > before) console.log('OrbitYT: removed ' + (removed - before) + ' ad block(s)');
      }
    } catch(e) {}
    return o;
  }
  console.log('OrbitYT: active on ' + location.host + location.pathname);
  try {
    // YouTube TV fetches data with xhr.responseType = 'json', which never goes through JSON.parse.
    var rd = Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype, 'response');
    Object.defineProperty(XMLHttpRequest.prototype, 'response', {
      configurable: true, enumerable: rd.enumerable,
      get: function(){
        var v = rd.get.call(this);
        if (this.responseType === 'json' && v && !this.__orbitPruned) { this.__orbitPruned = true; prune(v); }
        return v;
      }
    });
  } catch(e) {}
  var jp = JSON.parse;
  JSON.parse = function(){ return prune(jp.apply(this, arguments)); };
  try {
    var rj = Response.prototype.json;
    Response.prototype.json = function(){ return rj.apply(this, arguments).then(prune); };
  } catch(e) {}
  ['ytInitialPlayerResponse', 'ytInitialData'].forEach(function(name){
    var val;
    try {
      Object.defineProperty(window, name, {
        configurable: true, get: function(){ return val; }, set: function(v){ val = prune(v); }
      });
    } catch(e) {}
  });
  var css = 'ytd-ad-slot-renderer,ytm-promoted-sparkles-web-renderer,ytm-companion-ad-renderer,' +
    'ad-slot-renderer,ytm-ad-slot-renderer,#player-ads,ytd-promoted-sparkles-web-renderer,' +
    'ytd-banner-promo-renderer,ytm-statement-banner-renderer,ytd-display-ad-renderer,' +
    'ytd-in-feed-ad-layout-renderer,ytm-promoted-video-renderer,.ytp-ad-overlay-container' +
    '{display:none!important}';
  (function addCss(){
    if (!document.documentElement) return setTimeout(addCss, 50);
    var s = document.createElement('style'); s.textContent = css;
    document.documentElement.appendChild(s);
  })();
  var muted = false;
  setInterval(function(){
    var ad = document.querySelector('.ad-showing,.ad-interrupting');
    var v = (ad && ad.querySelector('video')) || document.querySelector('video');
    if (ad && v) {
      if (!v.muted) { v.muted = true; muted = true; }
      if (isFinite(v.duration) && v.duration > 0) v.currentTime = v.duration;
    } else if (muted && v) { v.muted = false; muted = false; }
    var b = document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button,' +
      '.ytm-skip-ad-button,button[class*="skip-ad"],[class*="ad-skip"] button');
    if (b) b.click();
  }, 300);
})();
"""
}
