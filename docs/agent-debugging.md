# Agent navigation on Android

Use these shortcuts to prepare a screen for inspection. Follow the normal user
path when testing search, gestures, shortcuts, transitions or Back. Direct
launches may replace the current screen and record a recent visit.

## Select a device

Run `adb devices -l` and set `ANDROID_SERIAL` to the requested serial. Always
pass it explicitly. Use the installed FossDebug build or update it in place
after `./gradlew :app:assembleFossDebug`. Never uninstall or clear app data.
Benchmark uses the same application ID and does not include the debug router.

## Existing intents

These commands use the normal exported activities. The package before the slash
is the installed Debug ID. The class after it uses the unsuffixed namespace.

```sh
lc_debug=com.absinthe.libchecker.debug
lc_detail=$lc_debug/com.absinthe.libchecker.domain.app.detail.ui.AppDetailActivity
lc_home=$lc_debug/com.absinthe.libchecker.domain.home.ui.MainActivity
target=com.android.chrome
adb -s "$ANDROID_SERIAL" shell am start -W -n "$lc_detail" \
  -a android.intent.action.SHOW_APP_INFO --es android.intent.extra.PACKAGE_NAME "$target"
```

To select a tab and highlight an exact row, add both reference extras.
For example, inspect LibChecker's own Internet permission.

```sh
adb -s "$ANDROID_SERIAL" shell am start -W -n "$lc_detail" \
  -a android.intent.action.SHOW_APP_INFO --es android.intent.extra.PACKAGE_NAME "$lc_debug" \
  --ei REF_TYPE 7 --es REF_NAME android.permission.INTERNET
```

| Tab | REF_TYPE | REF_NAME |
| --- | ---: | --- |
| native | 0 | SO filename, e.g. libc++_shared.so |
| service | 1 | Fully qualified component name |
| activity | 2 | Fully qualified component name |
| receiver | 3 | Fully qualified component name |
| provider | 4 | Fully qualified component name |
| static | 6 | Static library row name, when present |
| permission | 7 | Permission name |
| metadata | 8 | Manifest metadata key |
| signatures | 11 | Signature row name |

Type 5 (DEX) has no detail tab or implemented list reader.
Use the raw row name, including case. A translated label or SDK group title may
differ. The selected ABI, grouping, filters and installed splits affect matches.
The normal intent can fall back to a different tab without reporting an error.

```sh
adb -s "$ANDROID_SERIAL" shell am start -W -n "$lc_home" -a android.intent.action.APPLICATION_PREFERENCES
adb -s "$ANDROID_SERIAL" shell am start -W -n "$lc_home" -a com.absinthe.libchecker.intent.action.START_STATISTICS
adb -s "$ANDROID_SERIAL" shell am start -W -n "$lc_home" -a com.absinthe.libchecker.intent.action.START_SNAPSHOT
adb -s "$ANDROID_SERIAL" shell am start -W -n "$lc_home" -a com.absinthe.libchecker.intent.action.START_APP_LIST
```

The three START actions require the explicit MainActivity component. If an
OS rejects a custom action or restores a nested page, use the Debug route.

## Debug-only navigation

Use this for a tab without an item, a dialog, an internal screen, or an
observable result. The explicit activity requires `android.permission.DUMP`.
No extra app, root, plugin or persistent setting is needed. In a POSIX shell
define the helper once per session. Only use shell-safe tokens in this helper.
Quote special characters for both the host and device shells when invoking
`am` directly, especially a dollar sign in an inner class name.

```sh
lc_navigate() {
  lc_request=$(uuidgen)
  adb -s "${ANDROID_SERIAL:?select a device first}" shell am start -W \
    -n com.absinthe.libchecker.debug/com.absinthe.libchecker.ui.navigation.DebugNavigationActivity \
    --es id "$lc_request" --es page "$@"
}
lc_result() {
  adb -s "$ANDROID_SERIAL" logcat -d -v brief | grep -F "LC_NAV id=$lc_request "
}
lc_navigate detail --es package com.android.chrome --es tab service
lc_result
```

Pass every Debug parameter as a string with `--es`, including timestamps.
Typed numeric extras such as `--el to` are rejected with `invalid_request`.
Run one request at a time. `am start -W` waits for activity startup only.
Repeat `lc_result` until the matching ID has a terminal result. For live
observation use `adb -s "$ANDROID_SERIAL" logcat | grep -F "LC_NAV id=$lc_request "`.
Do not clear the device log. Inspect the final screen with AndroMeld.

| Task | Command |
| --- | --- |
| App list | `lc_navigate apps` |
| Statistics home | `lc_navigate statistics` |
| Permission statistics | `lc_navigate statistics --es tab permission` |
| Snapshot home | `lc_navigate snapshot` |
| Settings root | `lc_navigate settings` |
| Appearance or About | `lc_navigate settings --es tab appearance` or `lc_navigate settings --es tab about` |
| Chart home | `lc_navigate chart` |
| Chart by catalog ID | `lc_navigate chart --es tab builtin.abi` |
| Apps using a library | `lc_navigate reference --es tab native --es item libc++_shared.so` |
| Apps requesting Internet | `lc_navigate reference --es tab permission --es item android.permission.INTERNET` |
| App detail | `lc_navigate detail --es package com.android.chrome` |
| Native tab | `lc_navigate detail --es package com.android.chrome --es tab native` |
| Locate a component | `lc_navigate detail --es package com.absinthe.libchecker.debug --es tab activity --es item com.absinthe.libchecker.domain.home.ui.MainActivity` |
| Open a library dialog (Chrome builds containing this SO) | `lc_navigate detail --es package com.android.chrome --es tab native --es item libelements.so --es open info` |
| Open a permission dialog | `lc_navigate detail --es package com.absinthe.libchecker.debug --es tab permission --es item android.permission.INTERNET --es open info` |

- Detail accepts the tabs in the REF_TYPE table. Add `--es item` to locate
  a row. Add `--es open info` only for rows with a detail action (excludes
  signatures and metadata). Close existing dialogs before starting another request.
- Reference and statistics support native, service, activity, receiver,
  provider, permission, metadata and action. Statistics also accepts package
  and uid. Open those results through the rendered list to preserve membership.
  A temporary category applies while the statistics page is resumed. It leaves
  stored options, system-app visibility, the unmarked-only filter and thresholds unchanged.
  A pre-existing search also affects visible results.
- Charts use IDs from the device's selected catalog. An unavailable ID reports
  the currently selectable IDs. The command does not edit the catalog.

## Snapshots and tracking

`lc_navigate snapshot` opens the regular snapshot page. Run `lc_result` for
`timestamps=` lines in descending order, or `timestamps=none` if there is no
history. Use those exact millisecond values as strings. The following helper
selects the two most recent saved timestamps from that request.

```sh
lc_navigate snapshot
# Once lc_result shows state=visible, read the timestamp list.
lc_times=$(lc_result | sed -n 's/.* timestamps=//p' | tr ',' '\n')
newer=$(printf '%s\n' "$lc_times" | sed -n '1p')
older=$(printf '%s\n' "$lc_times" | sed -n '2p')
```

| Task | Command |
| --- | --- |
| Latest saved snapshot against installed apps | `lc_navigate snapshot --es from latest` |
| Older snapshot against installed apps | `lc_navigate snapshot --es from "$older"` |
| Two stored snapshots | `lc_navigate snapshot --es from "$older" --es to "$newer"` |
| One app against installed state | `lc_navigate snapshot --es from latest --es package com.android.chrome` |
| One app between saved snapshots | `lc_navigate snapshot --es from "$older" --es to "$newer" --es package com.android.chrome` |
| Tracking list | `lc_navigate track` |

- Omit `to` for installed apps. A historical range requires two distinct positive
  timestamps, oldest first. `latest` always means the newest saved timestamp.
- Live preview uses the regular snapshot list and its search and display filters.
  Replacing the previewed snapshot refreshes its rows. Deleting it or leaving
  the page restores the saved selection. History opens the comparison
  screen. Neither command captures, deletes, restores or selects a snapshot
  persistently. Opening tracking does not toggle any switches.
- Adding `package` queries the exact package independently of list filters.
  The detail screen receives a normal snapshot payload. `no_change` means the
  comparison returned no row for that package, including when absent on both
  sides. On `snapshot_not_found` or `snapshot_changed`, list timestamps again.
- `state=ready` reports the rendered list count or the loaded package detail.
  The result includes the resolved `from` and `to` (`live` for installed apps).

## Analyze a local APK without installing it

Pass a host file to the helper below. For example, after assembling FossDebug,
run `lc_analyze_apk app/build/outputs/apk/foss/debug/*.apk` with one matching APK.
This uses the Debug-only provider protected by `android.permission.DUMP`.
No storage permission, file picker or shared-storage copy is needed.

```sh
lc_analyze_apk() {
  [ "$#" -eq 1 ] && [ -s "$1" ] || return 1
  lc_upload=$(uuidgen) || return 1
  adb -s "${ANDROID_SERIAL:?select a device first}" shell content write \
    --uri "content://com.absinthe.libchecker.debug.debugapk/$lc_upload" < "$1" || return 1
  lc_navigate apk --es upload "$lc_upload"
}
```

Wait for `lc_result` to report `state=ready apkPackage=` and confirm the package.
The count is for the initial detail tab. Only one upload can be pending. A new
upload replaces the previous pending file. Opening it removes the inbox entry
and the regular APK importer owns the analysis copy. Re-upload on failure,
including after a consumed key returns `unavailable`. Use a unique key each time
and wait for the transfer to finish before launching analysis.

## Read the result

- `state=loading` means the router accepted a request. A newer valid request
  supersedes the previous one. Supply a unique ID of 1–64 letters, digits,
  dots, underscores or hyphens, or omit it for an autogenerated UUID.
- `state=visible` means the requested home or settings page is visible.
  App-list synchronization and snapshot comparison can still be running.
- `state=ready` means the target list or chart committed data. Check `count`,
  `type`, `item=found`, `dialog=info` or `chart` as applicable. Dialog visibility
  does not imply that remote library details finished downloading.
- If a statistics category or snapshot preview pauses before completion,
  `reason=interrupted` ends the request. Issue a fresh request after returning.
  `comparison_failed` means the comparison or row preparation failed even if
  the screen still shows a previous successful result.
- `state=error` includes a reason. Check category and parameter combinations
  for `invalid_request`, installation for `unavailable`, and the current rows for
  `item_not_found` or `ambiguous_item`. A missing static library tab reports
  `tab_unavailable`. A missing match never opens a different
  row. Inspect the screen and app logs on `load_failed` or `timeout` (90 seconds
  each for snapshot preparation and screen readiness).
  A missing router usually means the installed build is stale or not Debug.
