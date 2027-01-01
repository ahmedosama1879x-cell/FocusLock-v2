package com.focuslock.app.domain.shield

/**
 * Pure-JVM developer-safe bypass & NSFW AI preset packs for Piece 2 (`LOCK_KEY_WEBSITE_BLOCKS`).
 *
 * Strictly excludes developer, hosting, and study platforms (`github.com`, `vercel.com`,
 * `vercel.app`, `netlify.com`, `netlify.app`, `replit.com`, `glitch.com`, `stackoverflow.com`,
 * `google.com`, `gemini.google.com`, `notebooklm.google.com`, `chatgpt.com`, `claude.ai`,
 * `huggingface.co`, `translate.google.com`).
 */
object ShieldPresetPacks {

    /**
     * `translate.goog` composite proxy domains (keeping `translate.google.com` unblocked)
     * plus curated public web-proxy / browser-in-browser unblocker domains.
     */
    val PROXY_TRANSLATE_BYPASS_DOMAINS: List<String> = listOf(
        "translate.goog",
        "croxyproxy.com",
        "croxyproxy.rocks",
        "croxyproxy.net",
        "croxy.network",
        "croxy.org",
        "blockaway.net",
        "proxysite.com",
        "proxysite.cloud",
        "proxysite.one",
        "kproxy.com",
        "4everproxy.com",
        "plainproxies.com",
        "filterbypass.me",
        "genmirror.com",
        "hidester.com",
        "hide.me",
        "whoer.net",
        "rammerhead.org",
        "holyubofficial.net",
        "holy-unblocker.org",
        "interstellar.network",
        "incognito.red",
        "ultraviolet.network",
        "proxyium.com",
        "proxyorb.com",
        "proxypal.net",
        "proxyfree.org",
        "zend2.com",
        "zalmos.com",
        "hideip.co",
        "hidemyass.com",
        "anonymouse.org",
        "megaproxy.com",
        "atozproxy.com",
        "free-proxy.cz",
        "vpnbook.com",
        "proxy-server.info",
        "steganos.com",
        "browserling.com",
        "hyperbeam.com",
        "dogeunblocker.org",
        "shuttleproxy.com"
    )

    /**
     * Curated high-signal NSFW AI-adult, undress/nudify, and explicit AI character-chat domains.
     */
    val AI_ADULT_HUB_DOMAINS: List<String> = listOf(
        "spicychat.ai",
        "janitorai.com",
        "jani.com",
        "crushon.ai",
        "chub.ai",
        "venus.chub.ai",
        "candy.ai",
        "aidungeon.com",
        "undress.app",
        "undress.love",
        "undressai.com",
        "undress.cc",
        "undress.vip",
        "undress.xxx",
        "clothoff.io",
        "clothoff.net",
        "deepnude.cc",
        "deepnude.ca",
        "nudify.online",
        "nudify.vip",
        "soulgen.ai",
        "soulgen.net",
        "pornpen.ai",
        "pornpen.art",
        "porngen.art",
        "pornx.ai",
        "seduced.ai",
        "promptchan.ai",
        "promptchan.com",
        "createporn.com",
        "pornworks.ai",
        "pornworks.com",
        "deepmode.com",
        "make.porn",
        "icegirls.ai",
        "dreamgf.ai",
        "kupid.ai",
        "muah.ai",
        "pephop.ai",
        "yodayo.com",
        "moescape.ai",
        "dopple.ai",
        "nsfwcharacter.ai",
        "erogen.ai",
        "lustgf.ai",
        "girlfriendgpt.ai"
    )

    /** Developer, hosting, and study domains that must NEVER appear in any preset pack. */
    val DEVELOPER_SAFE_EXCLUSIONS: Set<String> = setOf(
        "github.com",
        "vercel.com",
        "vercel.app",
        "netlify.com",
        "netlify.app",
        "replit.com",
        "glitch.com",
        "stackoverflow.com",
        "google.com",
        "gemini.google.com",
        "notebooklm.google.com",
        "chatgpt.com",
        "claude.ai",
        "huggingface.co",
        "translate.google.com"
    )
}
