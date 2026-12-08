# Desktop Browser for Android

An Android browser that looks like a desktop browser in landscape and like a phone
browser in portrait. It runs real browser extensions: toolbar buttons with badges,
popups, options pages, content scripts, background scripts, and the tabs API.

| Landscape (desktop) | Portrait (mobile) |
|---|---|
| Tab strip on top; tabs shrink as you open more | One address bar at the top |
| Back / forward / reload / home, address bar | Back, forward, new tab, tab count, extensions and menu at the bottom |
| Pinned extension buttons and a puzzle-piece menu | Extensions under the puzzle button |
| Extension popups hang under their button | Extension popups open as a bottom sheet |
| Sites load in desktop mode (desktop user agent and viewport) | Sites load in mobile mode |

Turning the phone switches between the two layouts. Tabs, pages and popups stay put.
"Desktop site" in the menu sets a different mode for a single tab.

## Choosing the engine

To run extensions for real, the engine has to include a WebExtensions runtime. On Android
that leaves four options:

| Option | Real extensions? | Practical? |
|---|---|---|
| Android `WebView` (and Flutter webview plugins) | No. There's no extension runtime: content scripts can be faked, but popups, background pages, `chrome.tabs`, `webRequest` and the rest can't. | Easy, but it misses the goal |
| Fork Chromium (the Kiwi / Edge Canary / Lemur approach) | Yes, Chrome's own runtime | Needs a ~100 GB checkout and hours per build on a big machine, plus rebasing onto every Chromium release. Kiwi, the best-known fork, was discontinued in 2025. Too much for this project to maintain |
| Write our own extension runtime on top of WebView | Partly, and it never catches up | Reinventing the engine |
| **GeckoView** (Mozilla's engine, the one Firefox for Android uses) | **Yes, a full WebExtensions runtime.** It's the same API family as Chrome's, and it understands the `chrome.*` namespace | **A prebuilt library from Maven** |

**This project uses GeckoView.** It is the only production engine on Android that you can embed
as a library and that ships a complete WebExtensions implementation: background scripts,
content scripts, `browserAction` popups, `tabs`, `storage`, `webRequest` (blocking included,
which Chrome MV3 no longer allows), `declarativeNetRequest`, `runtime` messaging and options
pages. Most popular Chrome extensions also publish a Firefox version (uBlock Origin, Dark Reader,
Bitwarden, Grammarly and others), and those install unchanged.

**The UI is native Kotlin with Jetpack Compose, not Flutter.** The page and each extension popup
are native Gecko views. In Flutter each would be a platform view, which costs input latency and
causes compositing problems, especially for a popup floating over a page that is also a platform
view. Compose embeds them directly and still makes the two layouts easy to build.

## Two engine channels

| Build | Engine | Extensions it installs |
|---|---|---|
| `stable` | GeckoView release | Signed extensions from [addons.mozilla.org](https://addons.mozilla.org). Release GeckoView always enforces Mozilla's signature check |
| `nightly` | GeckoView nightly, with `xpinstall.signatures.required=false` | All of the above, plus unsigned `.xpi`/`.zip` files and **Chrome Web Store extensions** |

## Installing extensions

* **Firefox Add-ons:** open addons.mozilla.org (Menu → Extensions → Firefox Add-ons) and tap
  *Add to Firefox*. The browser catches the `.xpi`, shows the extension's permissions, then installs it.
* **Chrome Web Store** (nightly build): open an extension's page and tap **Add extension** in
  the blue bar. The browser downloads the `.crx` from Google's update server and converts it
  (`ext/CrxConverter.kt`):
  * strips the CRX2/CRX3 header to get the zip inside;
  * adds a stable Gecko id (`<store-id>@chrome-store`);
  * runs an MV3 `background.service_worker` as a Gecko background script (same file, same APIs);
  * removes Chrome-only keys and permissions Gecko would reject (`sidePanel`, `offscreen`, …).

  The extension's own code isn't touched.
* **From a file:** Extensions → *Install from file* takes `.xpi`, `.zip` or `.crx`.

From the Extensions screen you can switch an extension on or off, open its options, pin it to the
toolbar, or remove it.

## How extensions are wired (`ext/ExtensionManager.kt`)

* `WebExtensionController` installs, lists, enables, disables and uninstalls extensions. The
  `AddonManagerDelegate` keeps the UI in sync.
* `ActionDelegate` keeps each extension's toolbar button up to date: default and per-tab icon,
  title, badge text and badge colour. Pressing the button calls `action.click()`. Gecko then
  either fires `browserAction.onClicked` or asks for a popup through `onTogglePopup`, and the
  browser gives it a new `GeckoSession` to show the popup in.
* `TabDelegate` and `SessionTabDelegate` carry out `tabs.create`, `tabs.update({active})`,
  `tabs.remove` and `runtime.openOptionsPage`. `setTabActive` keeps `tabs.query({active:true})`
  correct.
* The install prompt uses a dynamic proxy, because GeckoView has changed its signature across
  versions (`onInstallPrompt` became `onInstallPromptRequest` and gained new response fields).
  The proxy shows our permission dialog and answers with whatever type the running engine expects.

## Building

Requirements: JDK 17 and the Android SDK (API 35).

```
./gradlew assembleStableRelease      # Mozilla-signed extensions only
./gradlew assembleNightlyRelease     # adds Chrome Web Store / unsigned extensions
./gradlew testStableDebugUnitTest
```

APKs are split per ABI (`arm64-v8a`, `armeabi-v7a`, `x86_64`) and land in
`app/build/outputs/apk/<flavor>/release/`. CI (`.github/workflows/build.yml`) builds both
flavors and uploads the APKs as an artifact.

`gradle.properties` sets `geckoviewVersion=+` (newest). Pin it (for example `146.+`) for
reproducible builds.

## Known limits

* **Chrome-only APIs** that Gecko lacks don't work: `chrome.sidePanel`, `chrome.offscreen`,
  `chrome.tabGroups`, and some `chrome.identity` flows. Extensions that depend on them install
  but those features stay inactive.
* **Popup size:** desktop Chrome sizes a popup to fit its content. GeckoView has no API for the
  content size, so the popup is 400 dp wide and up to 600 dp tall, shrunk to fit the screen
  (in portrait it's a sheet covering 75 % of the screen).
* **Unsigned extensions need the nightly engine.** Mozilla doesn't allow turning off signature
  checks in release GeckoView.
* Not built yet: bookmarks, history UI, sync, find-in-page and the page context menu.
