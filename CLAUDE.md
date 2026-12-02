# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

订阅账本 (SubscriptionLedger): a small personal Android app for tracking subscriptions, prepaid balances and payment history (local data only; the network is used solely to download exchange rates and app updates). Package `com.subledger.mobile`, minSdk 26, targetSdk 34, compileSdk 35. User-facing strings (UI text, toasts, exception messages) are written in Simplified Chinese; keep new strings consistent with that.

## Build

Requires the Android 35 SDK and JDK 17+.

```bash
./gradlew :app:assembleDebug     # debuggable, for development: app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease   # what CI ships: app/build/outputs/apk/release/app-release.apk
./gradlew :app:lintRelease       # Android lint; configured in app/build.gradle `lint {}`
```

CI: `.github/workflows/build.yml` runs `lintRelease` (any error fails the build; the text report is printed to the log and the HTML report uploaded), then `assembleRelease`, on pushes to `main`, uploading the APK unzipped as an artifact, and publishes a GitHub Release for `v*` tags. APKs are named `SubLedger-v<versionName>.apk` for tags and `SubLedger-v<versionName>-build<run>.apk` otherwise. **Only ship release builds:** a debug build is debuggable, so anyone with USB debugging on an unlocked phone could read the ledger and attachments through `adb run-as` (`allowBackup="false"` does not stop that). A tag build fails unless the tag is `v` + `versionName` (the in-app updater compares the two, so bump `versionName` before tagging); the release notes are the commit subjects since the previous tag, and the app shows them as the update's changes, so write commit subjects for users. When `SIGNING_KEYSTORE` is set (CI decodes it from repository secrets), `app/build.gradle` signs the release build with that fixed key so updates install over each other (without it, the release build uses the debug key); `versionCode` is `100 + GITHUB_RUN_NUMBER` (the offset keeps it above the builds from the old private repository, which reached 11; never lower it, or new builds cannot install over old ones). Never commit keystores (`*.jks` is gitignored).

There are no tests in the project yet (no `src/test` or `src/androidTest`, no test dependencies).

Without an Android SDK, you can still type-check all sources against Robolectric's framework jar (`org.robolectric:android-all:14-robolectric-10818077` from Maven Central, ~138 MB) with a stub `R` class. The stub must declare every resource the code references: `drawable.ic_notification`, `layout.widget`, `style.SheetOverlay`, `style.BrandColors`, and the `id.widget_*` ids from `res/layout/widget.xml` (the widget's root uses `android.R.id.background`). There is no device to run on in that setup, so UI changes are only checked by CI's `assembleDebug` and by hand.

```bash
javac --release 8 -nowarn -encoding UTF-8 -cp android-all.jar -d out R.java app/src/main/java/com/subledger/mobile/*.java
```

The same jar's real `org.json` classes can be put on the runtime classpath to exercise `LedgerStore.encode`/`decode` from a plain `main` harness.

## Hard constraints

- **No dependencies.** `app/build.gradle` declares no libraries: no AndroidX, no AppCompat, no Material Components, no Kotlin. Use only framework APIs (`android.app.Activity`, `AlertDialog`, `Notification.Builder`, `AppWidgetProvider`, `org.json`, `java.time`).
- **Java 8 source level** (`sourceCompatibility 1_8`). Lambdas are fine. Newer language features (`var`, records, switch expressions, text blocks) are not. `java.time` works without desugaring because minSdk is 26.
- **Network use is limited to exchange rates and app updates.** `INTERNET` exists only for:
  - `RateStore.download()` (GET `open.er-api.com/v6/latest/<BASE>`). The first download happens only when the user taps a button. After that, rates older than 12 hours refresh automatically when the app or the statistics screen opens. The UI must keep the "Rates By Exchange Rate API" attribution.
  - `Updater` (GET `api.github.com/repos/qbmzc/SubLedger/releases/latest`, then the release's APK from `github.com/qbmzc/SubLedger/releases/download/`), with a generic User-Agent. Automatic checks run at most once a day and can be turned off in settings.

  Never send subscription data off the device. `allowBackup="false"`. Backups (manual export and `AutoBackup`) are written only where the user points through the Storage Access Framework; the app itself never uploads them.
- **No XML layouts for app screens.** All activity UI is built in code. The only layout XML is `res/layout/widget.xml`, because `RemoteViews` requires one.
- **Attachments stay on the device** in `files/attachments/<id>.jpg|pdf`. They are never uploaded anywhere; "upload" in the UI means picking a file into the app.
- **Keep bookkeeping logic Android-free.** `Subscription`, `Wallet`, `Payment`, `TopUp`, `Attachment`, `Icons`, `Symbols`, `MonthlyReport`, `Ledger`, `Rates`, `Stats`, `Services` and `BackupZip` use only `java.*`, so they can be compiled and tested with a plain `javac --release 8` harness.
- **Colours come from `LedgerActivity.Palette`**, never literals in screens. The palette is chosen by role (`hero` is the strong surface behind `onHero` text, `heroText` is secondary text on it, `accent` is the accent for text and marks, `tint` is a soft accent background, `amber` marks warnings and destructive actions, `warn` is a soft warning background derived from `amber`, `raised` is a surface lifted above `line`, `scrim` dims behind sheets, `ripple` is the pressed overlay). On Android 12+ the palette is built from the wallpaper's tonal palettes (`system_accent*` / `system_neutral*`, Material You) unless the user turns it off in settings (SharedPreferences `appearance`/`dynamic`); then, and before Android 12, it is the app's own slate-and-blue `Palette.LIGHT` / `Palette.DARK`. The theme matches through `res/values-v31/` and `values-night-v31/` (dynamic accent and window background) and the `BrandColors` overlay, applied in `LedgerActivity.onCreate` when wallpaper colours are off. The widget uses `@color/widget_*` resources with night and `-v31` (wallpaper) variants.
- **Shapes are continuous-curvature.** Rounded surfaces use `Squircle` (via `shape()` / `ripple()`), not `GradientDrawable` corners; only full circles (e.g. switch knobs) use ovals.
- **Adaptive layout by window width** (`widthDp()`): compact < 600 dp (phones), `medium()` 600–839, `expanded()` ≥ 840 (desktop windows). Screens cap their content width and lay cards out with `grid(...)`/`columns(...)`; never assume a phone-width screen.

## Architecture

All source files are in `app/src/main/java/com/subledger/mobile/`.

### Model (pure Java, immutable)

- **`Subscription`**: created and copied through `Subscription.Builder` (`toBuilder()`). The constructor is the single validation point and throws `IllegalArgumentException`, which callers catch and show to the user. It covers the id/wallet UUIDs, the text field lengths, the year range 1900–9998, `reminderDays` −1..90, `splitWays` 1..99, at most 50 price points, and currency-scale checks through `validMoney`.
  - Billing period: `every` × `cycle` (`DAILY`, `WEEKLY`, `MONTHLY`, `QUARTERLY`, `HALF_YEARLY`, `YEARLY`), at most 3660 days or 1200 months. The constructor stores it in canonical form (whole weeks → `WEEKLY`, whole years → `YEARLY`, 3 and 6 months → `QUARTERLY`/`HALF_YEARLY` with `every` 1), so equal periods compare and display the same; `cycleLabel()` is the text ("每月", "每 2 年"), `periodDays()` orders periods. `perMonth` counts 365 days and 52 weeks a year.
  - Date math: `anchor` is the date the user entered. For `AUTO`, renewals are `anchor + n·period` (`occurrence`, `indexOnOrAfter`; day-based units step by days, the others by calendar months). For `MANUAL`/`ENDED`, `anchor` itself is the next date.
  - Optional fields:
    - `category`.
    - `trial`: the anchor is the trial end and first charge.
    - `splitWays`: `myShare()` divides by it.
    - `walletId`.
    - `cost`/`costCurrency`: an explicit real cost per period.
    - `prices`: old prices, appended by the editor when the amount or currency changes.
    - `recordedThrough`: see `Ledger.recordDue`.
    - `lastDue(today)`: the start of the running billing period (latest renewal ≤ today; for MANUAL, one cycle before the anchor), null for trials, ended subscriptions or before the first renewal.
    - `iconText`, `iconColor` (RGB), `iconSymbol` (a `Symbols` key), `iconImage` (id of `<id>.jpg` in the attachments folder): icon overrides, each null when automatic. A picture wins over the symbol, the symbol over the text; the colour fills the tile behind a symbol or text. `iconFile()` gives the picture's file name.
- **`Wallet`**: a prepaid balance, which may go negative. It can hold an optional `unitCost` in `costCurrency`. `topUp` updates the unit cost as a weighted average of the remaining balance and the new top-up.
- **`Payment`**: one recorded charge. It stores the bill (`amount`/`currency`) and the real `cost`/`costCurrency`, which is **fixed at record time** (converted to the base currency then, if a rate exists), so later rate changes never rewrite history. `Payment.idFor(subscriptionId, renewalDate)` is a name-based UUID, so re-recording or merging backups cannot duplicate a renewal.
- **`TopUp`**: one wallet top-up (amount in the wallet currency, plus an optional amount actually paid).
- **`MonthlyReport`**: a month's statement (not a backup): CSV with BOM (payments, top-ups, total of the user's share; cells are quoted and formula-defused) plus the month's payment and top-up files renamed `发票/<date> <title> <currency> <amount>.pdf|jpg` (unique, sanitized). `months(ledger)` lists months with records.
- **`Services`**: the quick-add catalogue (see "Common services" below).
- **`Icons`**: text badges. The user's text/colour win, else a `PRESETS` entry matched by keyword in the lower-case title (abbreviation + brand colour only; never bundle or download logos), else the title's first code point on an `AUTO` colour chosen by a stable hash. `Badge.textColor()` picks black or white by WCAG contrast; every `AUTO` colour must keep white text at ≥ 4.5:1.
- **`Symbols`**: the built-in icon symbols (generic line drawings such as a note, cloud or gamepad; never brand logos), each a key, a Chinese label and an outline on a 24-unit grid drawn through a `Pen` (Android `Glyph.path`, or Java2D for a plain-Java preview). Stroked 2 units wide with round caps and joins. Keys are stored in backups: never rename or remove one; adding one needs no version bump (unknown keys decode as none).
- **`Attachment`**: metadata for one JPEG or PDF file, owned by a subscription, a top-up or a payment (`ownerId`). `FILE_PATTERN` is the only file name accepted from backups.
- **`Ledger`**: a snapshot of subscriptions, wallets, payments, top-ups and attachments. The constructor drops top-ups of missing wallets and attachments of missing owners, so deleting any record also deletes its attachments. Inside `Ledger`, `with(...)` copies the snapshot while keeping the top-ups and attachments. Every bookkeeping rule is a method that returns a new `Ledger`:
  - `recordDue(rates, today)`: records each AUTO renewal in `(recordedThrough, today]`, deducts the paying wallet, ends trials, and sets `recordedThrough = today`. A subscription with no `recordedThrough` (migrated data) starts tracking without backfilling. `upsert` makes new subscriptions, and MANUAL→AUTO switches, start from yesterday.
  - `recordManualRenewal`: payment, wallet deduction, `anchor` moved one cycle forward, trial cleared.
  - `addPayment` (a backfill; never touches wallets), `removePayment(id, refund)`, `upsert`, `removeSubscription` (history is kept), `upsertWallet`, `removeWallet` (unlinks subscriptions), `merge` (by id; the backup wins).
  - `realCost(entry)`: the explicit cost, else the paying wallet's unit cost, else the bill. `payingWallet` only returns a wallet whose currency matches the bill.
  - `coverage(wallet, today)`: simulates future charges against the balance, which drives the "余额不足" (insufficient balance) warnings.
  - `topUp(record)`: updates the balance and the weighted unit cost. `removeTopUp`: subtracts the amount and leaves the unit cost unchanged. A new wallet's starting balance is recorded as its first top-up.
  - Invoices belong to billing periods: a period is a `Payment`, so its files are attachments owned by the payment id. Files owned by the subscription itself are "订阅资料" (not tied to a period). `paymentsOf(subscriptionId)` (newest first), `payment(id)`, `moveAttachment(id, owner)` (respects the per-owner cap), `regroupAttachments()` (one-time migration for data before v6: subscription-owned files move to the payment of the month they were added).
  - `addAttachments` (at most 20 per owner), `removeAttachment`, `keepFiles(predicate)` (used on import to drop attachments and clear icon pictures whose file is missing).
  - `fileNames()`: every stored file the ledger refers to (attachments and icon pictures). Pruning and the ZIP export use it.
- **`Rates`**: the base currency plus `fetched` and `manual` rates, both expressed as base units per 1 foreign unit. Manual rates win. `withBase` re-expresses the existing rates in the new base where it can.
- **`Stats`**: built from `(Ledger, Rates, today)`. The estimates (monthly, yearly, the 12-month projection, and the item/category/payment/cycle shares) use `realCost` and `myShare` over non-ended subscriptions. Projections skip charges already recorded today. Spent totals (this year, last 12 months) come from `Payment.mine`. Costs without a rate end up in `missing` and `unconvertedPayments`.

### Persistence

- **`LedgerStore`**: the whole `Ledger` is stored as one JSON string in SharedPreferences `ledger`/`subscriptions`, written with `commit()`. A `revision` counter changes on every save, so screens can tell when to re-render. `encode`/`decode` are also the user-facing backup format, currently **version 8** (`LedgerStore.VERSION`):
  - version 1: subscriptions only;
  - version 2: added the optional cost;
  - version 3: added the category, trial, split, wallet link, prices, `recordedThrough`, and the `wallets` and `payments` arrays;
  - version 4: added the `topUps` and `attachments` arrays;
  - version 5: added the subscription icon fields (`iconText`, `iconColor` as `#RRGGBB`, `iconImage`);
  - version 6: no shape change; marks invoices as kept per billing period. Decoding version < 6 runs `Ledger.regroupAttachments()` (the stored data is upgraded on the next save);
  - version 7: added the `DAILY` and `HALF_YEARLY` cycles and the optional `every` multiplier (written only when it is not 1);
  - version 8: added the optional `iconSymbol`.
  Older versions still decode. Ids must be unique across all arrays. **Changing the JSON shape changes the backup format.** Bump `VERSION` and keep decoding the older versions.
- **`BackupZip`**: the backup file is a ZIP containing `ledger.json` plus `attachments/<file>`. `read` extracts into a staging directory, accepts only `ledger.json` and names matching `Attachment.FILE_PATTERN` (this prevents zip slip), and enforces per-entry and total size caps. Import auto-detects ZIP vs plain JSON by the `PK\3\4` header, so old `.json` backups still import.
- **`AttachmentStore`** (Android): copies picked files into `cache/incoming` on a background thread. Images are re-encoded to JPEG with the longest edge at most 2400 px, EXIF rotation applied, transparent parts on white; PDFs are checked for the `%PDF` header. The files move into `files/attachments` on the UI thread right before `commit`. `commit` calls `prune`, which deletes unreferenced files, so a file must never sit in the attachments folder without a record about to be saved. `AttachmentStore` also provides thumbnails through an `LruCache`. Icon pictures follow the same rule: `iconSource` decodes the picked image (longest edge 2048 px) and suggests a background (edge colour for opaque pictures; white or black by content for transparent ones), the user frames it in `CropView`, and `saveIcon` writes the framed square as a 256 px JPEG over the chosen background. They are picked into `cache/incoming`, moved in by `moveIcon` just before the editor saves, discarded when the editor is cancelled.
- **`RateStore`**: SharedPreferences `rates`/`state`. All mutations go through `update(UnaryOperator)`, which is synchronized against background downloads. A download result is discarded if the base currency changed while it ran. Rates are **not** part of the backup.

### Android layer

- **`LedgerActivity`**: abstract base for every screen.
  - `Palette` (see the colour constraint above).
  - Edge to edge: `edgeToEdge(window, surface)` lets activity and sheet windows draw behind the system bars (legacy `SYSTEM_UI_FLAG_LAYOUT_*` flags, which work on every supported version); `bars(insets)` returns the bar insets plus the keyboard height, and views pad themselves. `insetLeft/Top/Right/Bottom` hold the latest values.
  - `Page`: the screen scaffold. Content scrolls under a pinned bar that turns opaque (with a hairline) once something scrolls under it; with a large title, the bar's compact title fades in when the large one scrolls away (iOS). Optional bar actions (`action`), an extended FAB (`fab`) that shrinks to its icon while scrolling down, and on expanded windows a side pane (`side`) that scrolls on its own. `screen(title, headerAction[, maxWidthDp])` is the standard sub-page (back button, large title) and keeps its scroll position across re-renders.
  - The view helpers: `column`, `row`, `panel`, `group`/`addRow`/`factRow` (grouped-table cards), `label`, `heading`, `amount` (tabular figures), `pill`, `action`, `tappable`, `input`, `suggestInput`, `check` (a `Switch` row), `segmented`, `options`, `pickerField`, `addField`, `hint`, `section`, `grid`/`columns`, `dp`, `money`, `percent`, `parseAmount`, `chooseDate`.
  - Dialogs: `sheet(title)` creates a `Sheet`; `menu(title, items, handlers, destructive)` is an action sheet; `alert()` is an `AlertDialog.Builder` whose dialogs get the palette surface and continuous corners. Use alerts only for short confirmations; forms, details and lists go in sheets.
  - `commit(Supplier<Ledger>)`, the write path. It also prunes attachment files.
  - `iconView(entry, title, size)`: the subscription icon (`IconDrawable`: picture or text badge on a continuous-corner tile, with a `line`-coloured ring). Shown on list cards, the details sheet, statistics item rows and payment rows (a deleted subscription falls back to a badge from the payment title).
  - Attachment actions shared by all screens: tap a tile to open `AttachmentActivity`, long-press for view / move to another period (`moveTargets`, `moveAttachment`) / delete (`deleteAttachment`); `refreshStrips()` rebuilds every visible strip.
  - Monthly export: `chooseMonthToExport()` and `exportMonth(month)` (SAF save dialog, `EXPORT_MONTH` handled in the base `onActivityResult`, `MonthlyReport.write` on a background thread).
  - `AttachmentStrip`, a thumbnail row with an add button for one owner. Strips rebuild themselves in `onResume`. Picking files goes through `pickAttachments`, with `PICK_ATTACHMENTS` handled in the base `onActivityResult`, so subclasses must call `super`. When the files are saved, the base class calls `onLedgerChanged()`, which subclasses override to re-render.
  - The background rate refresh.
  - The update check and sheet (`checkForUpdate(manual)`, `showUpdate`, `downloadUpdate`).
  - `onStop` runs `AutoBackup.runIfChanged`.
- **`Sheet`**: modal bottom sheet in its own full-screen transparent `Dialog` window (`R.style.SheetOverlay`). It rests at detents given as fractions of the room below the status bar (`detents(0.6f, 1f)`; short content gets fewer, close detents merge), follows the finger on its header, hands the gesture to its `ScrollView` and back (intercept plus nested scrolling), rubber-bands past the top, settles with a `Motion.Spring` that keeps the fling velocity, and closes when pulled down, tapped outside or backed out of. `unsaved(check)` makes those closes confirm first (`cancel()` does the same for a 取消 button); `dismiss()` closes without asking. The keyboard opens it fully. Header: `leading` text button, title (`titleOnScroll()` hides it until the body's own large title scrolls away), `trailing` button whose action returns true to close, or a close button. Capped at 640 dp and centred on wide windows.
- **`Squircle`**: drawable with continuous-curvature corners (Figma corner smoothing, 0.6 like iOS), per-corner radii, optional stroke and padding. `addTo(path, …)` is reused by `IconDrawable`. Its outline is the path on Android 13+ (which can clip) and a round rect before.
- **`Motion`**: `Spring` (damped harmonic, analytic, driven by `ValueAnimator` so the system animation scale applies), `pressable(view, scale)` (press-to-shrink `StateListAnimator`), `tick(view)` haptics, and the M3 `EMPHASIZED` easing.
- **`Segmented`**: segmented control whose thumb springs between segments; used for the list filter, the editor's cycle and mode, and the icon kind.
- **`Glyph`**: a few line icons (back, close, chevrons, plus, check) drawn in code so they take palette colours; also draws a `Symbols` symbol (`Glyph.path` caches its `Path`).
- **`CropView`**: frames a picked icon picture: drag and pinch under a fixed icon-shaped window (from the whole picture letterboxed on the background colour to a close-up), the rest dimmed; double tap toggles fill / whole. `region()` is the window in picture pixels.
- **`MainActivity`**: the list, summary (hero card with figures, wallet card), subscription editor sheet (the icon sits beside the name and opens the icon sheet: 文字 / 图标 / 图片 segments for text, a built-in symbol or a picture, plus colour swatches and hex colour for the first two; a picked picture opens the 调整图片 crop sheet with background choices; optional fields fold under "更多" unless already filled; closing with changes asks first) and details sheet (next renewal, facts, price changes, the latest billing periods, each with its invoice strip, an offer to backfill the running period when it has no payment, and a separate "订阅资料" strip), long-press quick actions on cards, and the backup nudge under the summary (`AutoBackup.nudge`: no backup yet, none for 30 days, or the automatic one failing; "以后再说" snoozes it for 30 days). The "设置" bar action opens `SettingsActivity`. Compact: one column with a large title; medium: hero and wallets side by side, cards in a grid; expanded: two panes (overview with shortcuts on the start side, the list beside it). `onResume` re-renders when the date or the store revision has changed, or when charges were just recorded; otherwise it only refreshes the summary card.
- **`SettingsActivity`**: grouped-table settings (rows built by `link`, `status` and `toggle`): 账本 shortcuts (wallets, history, statistics, monthly export); 备份与恢复 (the automatic-backup switch and folder, back up now, manual ZIP export, and import: SAF, background `Thread`, ZIP or JSON through a staging directory in the cache, merged after a confirmation); 续费提醒 (notification state, exact-alarm state when missing, battery-optimisation state with the request prompt, a test notification, app info, and `RenewalReminder.makerTip()` for the phone's brand); 外观 (wallpaper colours on Android 12+; every `LedgerActivity` recreates itself in `onResume` when that setting no longer matches its palette); 关于 (update check, auto-check switch, project page). It re-renders in `onResume`, since the user comes back from system settings.
- **`AutoBackup`** (Android): automatic backups into a folder picked with `ACTION_OPEN_DOCUMENT_TREE` (persisted URI permission; SharedPreferences `backup`: `tree`, `lastAt`, `lastRevision`, `error`, `snoozeUntil`). `LedgerActivity.onStop` calls `runIfChanged`, which backs up on a single background thread when the store revision differs from the last backup. Each day has one file, `订阅账本-自动备份-<date>.zip` (the `BackupZip` format), rewritten with mode `wt`; only the newest `KEEP` (7) files matching that exact pattern are kept, and nothing else in the folder is touched. The app uploads nothing: the backup leaves the device only if the user picks a folder another app syncs. A manual export also counts as a backup (`exported`).
- **`AttachmentActivity`**: viewer for one attachment. Images are scaled to the content width (at most 960 dp); PDFs show their first 5 pages through `PdfRenderer`. Shows which record owns the file, with "move to another period" and delete buttons.
- **`StatsActivity`**: totals, the custom-drawn `MonthBars` view (grows in once per visit; tap a bar to open that month's charges in a sheet), the share rows, and rate management (rate and base-currency sheets). Medium and wider windows show two columns.
- **`WalletsActivity`**: wallet cards (in a grid on wider windows) with coverage and top-up records, plus create, edit, top-up and delete sheets. Each top-up has a details sheet with its invoices.
- **`HistoryActivity`**: payments grouped by month in grouped-table cards (each month header has an export button), optionally filtered by the `SUBSCRIPTION` or `WALLET` extra. Tapping a payment opens its details sheet with receipts. It supports manual backfill and deletion with an optional wallet refund.
- **`RenewalReminder`**: a `BroadcastReceiver` and the static `refresh(context)`, which is idempotent. It records due charges (`LedgerStore.recordDue`), updates the widget, and posts due reminders at 09:00 local time. Trials get "试用即将结束" (trial ending soon) wording, and an insufficient wallet is mentioned in the text. A receipt `"<renewalDate>/<reminderDays>"` per subscription id in SharedPreferences `reminders` prevents duplicate posts, and a single alarm is scheduled: `setExactAndAllowWhileIdle` when exact alarms are allowed (`USE_EXACT_ALARM` on 13+, `SCHEDULE_EXACT_ALARM` granted by default on 12), else the inexact `setAndAllowWhileIdle`. `test`, `exactAllowed`, `unrestricted` (battery optimisation) and `makerTip` serve the reminder section of the settings screen. It runs on boot, package replace, time/timezone change, its own alarm, `MainActivity.onResume`, widget updates, and after every `commit`.
- **`LedgerWidget`**: an `AppWidgetProvider` (`res/xml/ledger_widget.xml`, 6-hour update period). `onUpdate` calls `RenewalReminder.refresh`, which calls `LedgerWidget.update`. The root is `@android:id/background`, so Android 12+ launchers round it with their own radius and animate opening the app.
- **`Updater`** / **`UpdateStatus`**: app updates from the latest GitHub Release of the public repository `qbmzc/SubLedger`. The check and the update sheet live in `LedgerActivity` (`checkForUpdate`). `MainActivity.onResume` checks at most once a day (SharedPreferences `updates`: `auto`, `checkedAt`, and `skip` for a tag the user skipped); settings has a manual check and the on/off switch. A newer tag (`Updater.newer`, dotted numbers) opens the update sheet (version, size, notes via `plainNotes`), deferred until the activity has window focus so it never stacks on another sheet. Installing needs the user's "install unknown apps" permission (`REQUEST_INSTALL_PACKAGES`; the sheet sends them to the setting). The APK is streamed into a `PackageInstaller` session, checked against the release's size and GitHub's SHA-256 `digest`, and committed; `UpdateStatus` (a receiver) opens the system confirm screen and reports failures. Android only accepts an APK signed with the same key, which is why CI's signing key must never change.
- **App icon**: adaptive (`mipmap-anydpi/ic_launcher.xml`) with a monochrome layer for Android 13 themed icons.

### Write-path invariant

Every mutation goes through `commit(() -> ledgerStore().load().<operation>(...))`. It saves the result and runs `RenewalReminder.refresh`, which also updates the widget. Callers then re-render. When an edit changes the anchor, cycle, mode, trial or `reminderDays`, when a manual renewal is recorded, or when a subscription is deleted, call `RenewalReminder.clearReceipt(id)` **before** `commit`. Otherwise the stale receipt suppresses the new reminder or leaves an orphaned notification.

### Common services

`Services` (pure Java) lists common services with a name, category, usual currency and cycle, never a price. Every name must match an `Icons.PRESETS` keyword so its badge shows the brand colour. The editor of a new subscription has "从常见服务选择", which opens `pickService` and fills the form in place; the empty list's "从常见服务添加" opens the picker first and then the editor prefilled (`editor(null, service)`). The editor's cycle control offers 每周/每月/每季/半年/每年 and 自定义 (a count of 天/周/个月/年).

## Distribution note (from README)

The prebuilt test APK is signed with a test key. Users who switch to a self-built APK must export a backup (ZIP with attachments), uninstall, install the new build, then import. Keep the same signing key for future updates.
