// Daftar blokir iklan: jaringan iklan umum + popunder/iklan situs dewasa & streaming.
// Diperiksa per permintaan oleh background.js (domain induk ikut terblokir).
const AD_HOSTS = new Set((
  // iklan umum
  "doubleclick.net googlesyndication.com googleadservices.com googletagservices.com adservice.google.com 2mdn.net " +
  "google-analytics.com adnxs.com adsrvr.org advertising.com criteo.com criteo.net taboola.com outbrain.com " +
  "scorecardresearch.com quantserve.com rubiconproject.com pubmatic.com openx.net casalemedia.com amazon-adsystem.com " +
  "moatads.com adform.net smartadserver.com media.net revcontent.com mgid.com zedo.com yieldmo.com teads.tv " +
  "sharethrough.com 33across.com bidswitch.net contextweb.com lijit.com sovrn.com indexww.com spotxchange.com " +
  "springserve.com adsafeprotected.com doubleverify.com serving-sys.com adcolony.com inmobi.com unityads.unity3d.com " +
  "applovin.com ads.pubmatic.com adition.com adtech.de adtechus.com bidtheatre.com improvedigital.com " +
  // popunder / klik iklan / jaringan dewasa
  "exoclick.com exosrv.com exdynsrv.com magsrv.com realsrv.com juicyads.com trafficjunky.net trafficjunky.com " +
  "ero-advertising.com clickadu.com propellerads.com propeller-tracking.com popads.net popcash.net adsterra.com " +
  "highperformanceformat.com highrevenuenetwork.com profitablegatecpm.com effectivegatecpm.com profitabledisplaynetwork.com " +
  "revenuecpmgate.com hilltopads.net hilltopads.com adcash.com ad-maven.com admaven.com onclickads.net onclkds.com " +
  "tsyndicate.com adspyglass.com plugrush.com trafficstars.com tsyndicate.com adtng.com clickaine.com dolohen.com " +
  "richads.com bidgear.com adxpansion.com monetag.com popunderjs.com mobtrks.com bitmedia.io a-ads.com coinzilla.com " +
  "cpmstar.com adk2x.com ad4m.at tubecorporate.com trafficfactory.biz clicksor.com adskeeper.com lentainform.com " +
  "foxnetworkadsa.com ads.exoclick.com eroadvertising.com adnium.com acscdn.com"
).split(" "));

const AD_RX = [
  /\/adsbygoogle\.js/i,
  /\/pagead\/(js|ads|conversion)/i,
  /\/popunder[\w.-]*\.js/i,
  /\/(popads|popcash|clickadu)[\w.-]*\.js/i
];

// CSS pengintai elemen iklan umum (hanya selector yang aman).
const COSMETIC = [
  "ins.adsbygoogle", ".adsbygoogle", "[id^='google_ads']", "[id^='div-gpt-ad']",
  "iframe[src*='doubleclick.net']", "iframe[src*='googlesyndication']", "iframe[src*='exoclick']",
  "iframe[src*='exosrv']", "iframe[src*='juicyads']", "iframe[src*='trafficjunky']", "iframe[src*='adsterra']",
  "iframe[src*='magsrv']", "iframe[src*='realsrv']", "iframe[src*='clickadu']", "iframe[src*='propellerads']",
  "a[href*='exoclick.com']", "a[href*='juicyads.com']", "a[href*='trafficjunky']", "a[href*='clickadu']",
  "a[href*='magsrv.com']", "a[href*='realsrv.com']",
  ".ad-banner", ".ads-banner", ".banner-ad", ".banner-ads", ".advertisement", ".advert", "#ad-banner"
].join(",") + "{display:none!important;visibility:hidden!important}";
