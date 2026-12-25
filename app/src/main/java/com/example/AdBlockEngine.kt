package com.example

import android.net.Uri
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight, zero-allocation-friendly embedded host & URL tracker blocker.
 * Performs fast parent-domain suffix lookups against known ad networks,
 * analytics collectors, fingerprinting endpoints, and tracking pixels.
 */
object AdBlockEngine {

    private val blockedCounter = AtomicLong(0L)

    val blockedCount: Long
        get() = blockedCounter.get()

    fun resetCounter() {
        blockedCounter.set(0L)
    }

    fun recordBlocked() {
        blockedCounter.incrementAndGet()
    }

    private val blockedDomains: HashSet<String> = hashSetOf(
        // Google Ads & Analytics
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "google-analytics.com",
        "googletagmanager.com",
        "googletagservices.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "tpc.googlesyndication.com",
        "analytics.google.com",
        "stats.g.doubleclick.net",
        "googleoptimize.com",

        // Meta / Social Trackers
        "connect.facebook.net",
        "pixel.facebook.com",
        "an.facebook.com",
        "graph.facebook.com",
        "analytics.tiktok.com",
        "business-api.tiktok.com",
        "ads-api.twitter.com",
        "ads-twitter.com",
        "analytics.twitter.com",
        "static.ads-twitter.com",
        "px.ads.linkedin.com",
        "snap.licdn.com",
        "tr.snapchat.com",
        "sc-static.net",
        "ct.pinterest.com",
        "analytics.pinterest.com",
        "events.reddit.com",
        "alb.reddit.com",

        // Ad Exchanges, DSPs & SSPs
        "adnxs.com",
        "ib.adnxs.com",
        "pubmatic.com",
        "ads.pubmatic.com",
        "rubiconproject.com",
        "fastlane.rubiconproject.com",
        "openx.net",
        "casalemedia.com",
        "criteo.com",
        "criteo.net",
        "static.criteo.net",
        "bidder.criteo.com",
        "taboola.com",
        "cdn.taboola.com",
        "trc.taboola.com",
        "outbrain.com",
        "widgets.outbrain.com",
        "log.outbrain.com",
        "amazon-adsystem.com",
        "aax.amazon-adsystem.com",
        "c.amazon-adsystem.com",
        "media.net",
        "contextual.media.net",
        "smartadserver.com",
        "indexww.com",
        "advertising.com",
        "adform.net",
        "track.adform.net",
        "bidswitch.net",
        "sharethrough.com",
        "triplelift.com",
        "yieldmo.com",
        "teads.tv",
        "moatads.com",
        "doubleverify.com",
        "adsafeprotected.com",
        "serving-sys.com",
        "zedo.com",
        "revcontent.com",
        "mgid.com",
        "propellerads.com",
        "popads.net",
        "popcash.net",
        "exoclick.com",
        "juicyads.com",
        "trafficjunky.com",
        "adsterra.com",
        "onclickads.net",
        "hilltopads.net",
        "bidvertiser.com",
        "infolinks.com",
        "buysellads.com",
        "carbonads.net",
        "srv.carbonads.net",
        "monetize.js",
        "unityads.unity3d.com",
        "applovin.com",
        "vungle.com",
        "ironsrc.com",
        "chartboost.com",
        "tapjoy.com",
        "inmobi.com",
        "smaato.net",
        "mopub.com",
        "flurry.com",
        "adcolony.com",

        // Analytics, Telemetry & Session Replay
        "scorecardresearch.com",
        "sb.scorecardresearch.com",
        "quantserve.com",
        "pixel.quantserve.com",
        "hotjar.com",
        "static.hotjar.com",
        "script.hotjar.com",
        "fullstory.com",
        "rs.fullstory.com",
        "mixpanel.com",
        "api.mixpanel.com",
        "cdn.mxpnl.com",
        "amplitude.com",
        "api.amplitude.com",
        "api2.amplitude.com",
        "segment.io",
        "segment.com",
        "api.segment.io",
        "cdn.segment.com",
        "heap.io",
        "heapanalytics.com",
        "mouseflow.com",
        "crazyegg.com",
        "smartlook.com",
        "clarity.ms",
        "newrelic.com",
        "js-agent.newrelic.com",
        "bam.nr-data.net",
        "sentry.io",
        "bugsnag.com",
        "chartbeat.com",
        "static.chartbeat.com",
        "ping.chartbeat.net",
        "parsely.com",
        "omtrdc.net",
        "demdex.net",
        "2o7.net",
        "everesttech.net",
        "bluekai.com",
        "krxd.net",
        "rlcdn.com",
        "adsrvr.org",
        "match.adsrvr.org",
        "agkn.com",
        "exelator.com",
        "eyeota.net",
        "tapad.com",
        "mathtag.com",
        "rfihub.com",
        "turn.com",
        "crwdcntrl.net",
        "lotame.com",
        "bkrtx.com",
        "branch.io",
        "app.link",
        "adjust.com",
        "appsflyer.com",
        "kochava.com",
        "braze.com",
        "onesignal.com",
        "intercom.io",
        "widget.intercom.io",
        "cookiebot.com",
        "onetrust.com",
        "cdn.cookielaw.org",
        "consensu.org",
        "quantcast.mgr.consensu.org",
        "trustarc.com",
        "ads.yahoo.com",
        "analytics.yahoo.com",
        "bat.bing.com",
        "yandex.ru",
        "mc.yandex.ru",
        "an.yandex.ru",
        "adfox.ru",
    )

    private val suspiciousPathMarkers = listOf(
        "/pagead/",
        "/adsbygoogle",
        "/gtag/js",
        "/gtm.js",
        "/fbevents.js",
        "/pixel.gif",
        "/track.gif",
        "/beacon.js",
        "/analytics.js",
        "/prebid",
        "/openrtb",
        "/popunder",
    )

    fun isBlocked(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "http" && scheme != "https") return false

        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        if (host.isEmpty()) return false

        // Walk parent domain suffixes: sub.a.doubleclick.net -> a.doubleclick.net -> doubleclick.net
        var candidate = host
        while (true) {
            if (blockedDomains.contains(candidate)) return true
            val dotIndex = candidate.indexOf('.')
            if (dotIndex < 0 || dotIndex >= candidate.length - 1) break
            candidate = candidate.substring(dotIndex + 1)
        }

        val lowerPath = (uri.encodedPath ?: "").lowercase(Locale.ROOT)
        if (lowerPath.isNotEmpty()) {
            for (marker in suspiciousPathMarkers) {
                if (lowerPath.contains(marker)) return true
            }
        }
        return false
    }

    private val cryptoMinerDomains: HashSet<String> = hashSetOf(
        "coinhive.com",
        "coin-hive.com",
        "cryptoloot.pro",
        "crypto-loot.com",
        "minero.cc",
        "webminepool.com",
        "webmine.cz",
        "monerominer.rocks",
        "jsecoin.com",
        "authedmine.com",
        "miner.pr0gramm.com",
        "ppoi.org",
        "coinnebula.com",
        "coinimp.com",
        "hostingcloud.racing",
    )

    private val minerPathMarkers = listOf(
        "coinhive",
        "cryptonight",
        "webminer",
        "monero-miner",
        "wasm-miner",
        "miner.js",
        "miner.min.js",
        "keylogger",
    )

    private val scriptExtensions = listOf(
        ".js", ".mjs", ".cjs", ".wasm",
    )

    private val dangerousExecutableExtensions = listOf(
        ".exe", ".msi", ".bat", ".cmd", ".ps1", ".vbs", ".vbe",
        ".jse", ".wsf", ".hta", ".scr", ".sh", ".jar",
    )

    fun isCryptoMiner(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        var candidate = host
        while (true) {
            if (cryptoMinerDomains.contains(candidate)) return true
            val dotIndex = candidate.indexOf('.')
            if (dotIndex < 0 || dotIndex >= candidate.length - 1) break
            candidate = candidate.substring(dotIndex + 1)
        }
        val lowerFull = url.lowercase(Locale.ROOT)
        return minerPathMarkers.any { lowerFull.contains(it) }
    }

    fun isSuspiciousScriptOrExecutable(
        url: String,
        secFetchDest: String? = null,
        acceptHeader: String? = null,
    ): Boolean {
        if (isCryptoMiner(url)) return true

        val dest = secFetchDest?.lowercase(Locale.ROOT)?.trim().orEmpty()
        if (dest == "script" || dest == "worker" || dest == "sharedworker" || dest == "serviceworker") {
            return true
        }

        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme == "javascript" || scheme == "data" || scheme == "vbscript") {
            return true
        }
        if (scheme != "http" && scheme != "https") return false

        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        // Never block internal search assets or DDG privacy favicons
        if (host == "cinder.local" || host == "icons.duckduckgo.com") return false

        val path = (uri.encodedPath ?: "").lowercase(Locale.ROOT)
        if (scriptExtensions.any { path.endsWith(it) }) return true
        if (dangerousExecutableExtensions.any { path.endsWith(it) }) return true

        val accept = acceptHeader?.lowercase(Locale.ROOT).orEmpty()
        if (accept.contains("application/javascript") || accept.contains("text/javascript")) {
            return true
        }

        return false
    }
}
