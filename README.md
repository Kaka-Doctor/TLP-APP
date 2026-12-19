# Teacher's Lesson Plan — Android app

Native Android (Kotlin + Views + Material 3) twin of the AppCreator24 app
**TEACHER'S LESSON PLAN**.

| Item | Value |
| --- | --- |
| Package | `teachers.lessonplan` |
| Version code / name | `8` / `8` |
| Min / target SDK | 24 / 36 |
| Ads | Google AdMob only (`play-services-ads:23.6.0`) |
| Default theme | **Sky** (the bluish colour of the original bottom menu) |
| Content source | `config/app_config.json` + `images/` |
| Google services | `app/google-services.json` (Firebase / Google Services plugin `4.4.4`) |

## Build

Requirements: JDK 17, Android SDK (compileSdk 36).

```powershell
$env:JAVA_HOME = 'C:\Users\MIEMBENI\jdk17\jdk-17.0.20.1+1'
.\gradlew.bat assembleRelease -Poffline=true --console=plain
```

The release APK is written to `app/build/outputs/apk/release/app-release.apk`.
Signing details are read from `keystore.properties` (see
`keystore.properties.example`). `app/google-services.json` is processed by
the Google Services Gradle plugin during the build.

During every build the Gradle task `syncContent` copies `config/` and
`images/` from the project root into the APK assets, so the bundled offline
content always matches the repository.

## Changing the app content (no code changes)

Everything on the main screen, inside sections, and in the bottom menu is
driven by **`config/app_config.json`** and **`images/`**.

### Top-level fields

| Field | Meaning |
| --- | --- |
| `appName` | Title shown in the top ribbon on Home. |
| `shareSubject`, `shareText` | Exact text used by the Share button. |
| `playStoreUrl` | Play Store link used by Info → Play Store page. |
| `splash.durationMs`, `splash.background` | Splash timing/background. |
| `home` | Section id opened first (currently `home_free`). |
| `bottomMenu` | Array of bottom-menu tabs. |
| `sections` | Map of every section id to its screen definition. |

### Bottom menu

```json
"bottomMenu": [
  { "label": "HOME", "icon": "mb_it1306598", "action": "section", "section": "home_free" },
  { "label": "TIE BOOKS", "icon": "mb_it1306600", "action": "section", "section": "tie_books" }
]
```

Add another tab by adding another object. `icon` can be a bundled image name
from `images/` (e.g. `mb_it1306598` → `images/mb_it1306598.webp`) or an
`https://` URL.

### Sections

```json
"home_free": {
  "title": "Home",
  "type": "cards",
  "bannerImage": "cardmain_8151324",
  "bannerTitle": "📚 📖 Teacher's Lesson Plan 📝 💡",
  "bannerColor": "#5E7C8B",
  "description": "Bonyeza eneo unalohitaji ...",
  "columns": 2,
  "nativeAd": false,
  "items": [ ... ]
}
```

* `type: "cards"` — normal screen. `columns` is `1` or `2`.
  * `bannerImage` — optional banner image name/URL.
  * `bannerTitle` / `bannerColor` — optional coloured title bar under the banner.
  * `description` — optional paragraph under the banner.
  * `nativeAd` + `nativeAdPosition` (`"top"` or `"bottom"`) — shows a labelled
    ("Ad · Sponsored") native ad on buy/download screens and on the TIE BOOKS
    screen. Set `"nativeAd": false` to remove it from a screen.
* `type: "html"` — opens a bundled file from `assets/html/`
  (`"htmlFile": "teacher_tools.html"`) inside the in-app browser.
* `type: "url"` — opens `"url"` in Chrome Custom Tabs / the system browser.

### Items (options)

```json
{
  "title": "PRIMARY 🇺🇸",
  "subtitle": "English Medium",
  "image": "opt_17955213",
  "action": "url",
  "url": "https://online-tie-books-primary.netlify.app/primary-eng-lesson-plan/",
  "popup": false,
  "rewardKey": "lp_primary_eng"
}
```

* `image` — image name from `images/` or an `https://` URL. Leave empty/omit
  for a text-only button (as on the TIE BOOKS screen).
* `action`:
  * `"url"` — opens `url`. `popup: true` opens it in the **in-app WebView**;
    `popup: false` opens Chrome Custom Tabs / external browser (AppCreator
    `popup` semantics). The five lesson-plan icons and the two TIE BOOKS
    buttons all use `popup: false`, so they open in the phone browser.
  * `"section"` — opens another section id in `"section"` (cards → native
    screen, html/url sections → WebView / browser).
  * `"html"` — opens `"htmlFile"` from `assets/html/`.
* `rewardKey` — marks one of the five lesson-plan icons. Every 10th open of
  the **same** icon offers an optional rewarded video (30 minutes ad-free).
  Counts are kept per key on the device.

### Images

Put images in `images/` at the project root. Supported extensions: `.webp`,
`.png`, `.jpg`, `.jpeg`. Reference them by name without extension. The images
present at build time are packed into the APK for offline use. If the app
meets an image name that is not bundled (for example a new picture you added
to `images/` on GitHub), it also tries to load it from
`https://raw.githubusercontent.com/Kaka-Doctor/TLP-APP/main/images/`.
You can also give a full `https://` URL as the image reference.

## Remote content updates (GitHub → app)

The app fetches, in order:

```
https://tlp-app.netlify.app/config/app_config.json            (immediate, no-cache)
https://raw.githubusercontent.com/Kaka-Doctor/TLP-APP/main/config/app_config.json
```

* The Netlify site is linked to the **GitHub repo `Kaka-Doctor/TLP-APP`**
  (branch `main`) and redeploys automatically after every push/commit.
* The bundled copy inside the APK is always used when offline or when both
  remote sources fail.
* A successfully fetched copy is cached in SharedPreferences and used on the
  next launch.
* Info → **Refresh Content** forces an immediate check.
* Logcat tag `TLP-Config` shows which source answered (`fetched from …`).

### How to change the app from GitHub (no Android Studio needed)

1. Open `https://github.com/Kaka-Doctor/TLP-APP` in a browser and sign in.
2. To change **links, card titles, subtitles, share text, bottom menu, ad
   placement, etc.**, open `config/app_config.json` → pencil (Edit) → make the
   change → **Commit changes**.
   * Example — change a lesson-plan link: find the card object with
     `"rewardKey": "lp_primary_eng"` and edit its `"url"` value.
   * `"popup": true` opens a link inside the app; `"popup": false` opens it in
     the phone browser.
3. To add or replace a **picture**, upload it to the `images/` folder (same
   filename and extension replaces it for a future rebuild; a new filename can
   be used right away by putting its name in the config).
4. Reopen the app (or tap Info → Refresh Content) — the app downloads the new
   `config/app_config.json` automatically.

The repository root is the `android-app` project folder, so the Android
source code and `config/` + `images/` sit together. Netlify serves the
repository root and `netlify.toml` disables caching for `/config/*`, so every
commit on `main` is live in the app as soon as Netlify finishes its automatic
deploy (usually a few seconds). The raw GitHub URL works too because the
repository is public.

## Features

* Top bar ribbon with logo, screen title, Share, Settings and Info.
* Share text taken from AppCreator24 General info → Share.
* Bottom menu built from config (HOME, TIE BOOKS, …).
* Settings sheet: 5 font families, text size slider (12–60), 4 colour themes
  (Sky default, Green, Rose, Dark), reset.
* Info sheet: Privacy Policy, Rate the App, About Us, Refresh Content,
  Play Store page.
* 2-second image-only splash screen from the original artwork.
* Double-back to exit on Home.
* In-app browser (WebView) for `popup=1` links and HTML sections, including
  the YouTube embed lesson-plan video. The five lesson-plan icons, the TIE
  BOOKS buttons and the Instagram card use `popup=0` so they open in the
  phone browser / installed app.
* Google Services (`google-services.json`) integrated through the
  `com.google.gms.google-services` Gradle plugin.
* Friendly offline screen in the WebView with **Try Again** (no raw error page
  or URL shown) when the phone has no Internet connection.
* Downloads (data:, blob:, http/https) saved to
  `Downloads/Teachers Lesson Plan/`. The generator's **Download As PDF** button
  builds the plan directly on the device and saves
  `Teacher Lesson Plan-<date>-<time>.pdf` to that folder without the system
  print dialog (up to 10 A4 pages; longer plans fall back to the Android
  print/PDF dialog). Page breaks avoid cutting table rows, headings and
  content boxes.
* Social links open the installed app: Instagram (`com.instagram.android`),
  Facebook, WhatsApp, Telegram, TikTok, X/Twitter and YouTube, with the
  browser as fallback. Web-page buttons using `instagram://`, `fb://`,
  `whatsapp://`, `tg://` or `intent://…` links are handled too (for example
  the "Open Instagram" button), instead of showing "No app can open this
  link".
* Banner ad at the bottom of the app, always above the phone's navigation
  bar: above the bottom menu on Home / sections, and at the bottom of in-app
  WebView screens, when online and not in a rewarded ad-free window.
* Ads:
  * App ID `ca-app-pub-1140937653257402~7886453557`
  * Banner `…/7459595064` — bottom of the app, above the bottom menu, and in
    the in-app browser screens.
  * Interstitial `…/8835674305` — after every 15 interactions.
  * App open `…/2357826717` — every 15th app launch.
  * Rewarded `…/1898846152` — every 10th open of the same lesson-plan icon,
    with an opt-in dialog; reward is 30 minutes without ads.
  * Native `…/3959333751` — top/bottom of Buy Schemes, Buy Log-books,
    Buy Notes, Download Maarifa, Download Games and Download Movies screens,
    and the TIE BOOKS screen (label shown as "Ad · Sponsored").

## Privacy

The app collects no personal data. Settings and ad counters are stored only
on the device. Ads are served by Google AdMob. Full text is in
`res/values/strings.xml` (`privacy_body`) and inside the app.
