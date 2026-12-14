# Library: earlier versions and Roll Back

Why: on Dec 10 display program 1.6.0 didn't start on the pocket C3 ("Didn't start" screen, the
display only offering its Wi-Fi), and the Library held 1.6.0 alone, so the app had no way back.
The release step (`tools/publish_release.sh`) deletes every file the new build doesn't make, so
each push threw the previous program away.

## What changes

### 1. The release keeps earlier versions (firmware/scripts/build_library.py, CI)

- The build reads the list that is published now (`--previous URL`, the release's library.json).
  For each program it carries forward the published build and its `older` list: it downloads each
  file again into the output (checking size and SHA-256), so the release keeps it.
- A version equal to the new one is dropped (a rebuild of the same version replaces it), and so is
  any version in the item's `broken` list in `firmware/library/library.json` (1.6.0 goes there:
  it is never offered as a way back).
- `keep` in library.json pins earlier versions to a commit: `{"version": "1.5.0", "commit":
  "<sha>"}`. A pinned version missing from the published history is rebuilt from that commit
  (its own sketch, library and board header, via `git worktree`). This seeds the history now:
  1.5.0 from b7ef232, the last commit the release served 1.5.0 from. After that, carrying forward
  keeps it.
- Every pinned (`keep`) version, plus up to 3 other earlier versions per program, newest version
  first. (Before Dec 14 2026 pins counted toward the 3, so publishing 1.9.2 pushed 1.6.5 out.) A file that can't be downloaded
  or doesn't match is left out with a warning; the build doesn't fail for it.
- Published list, still schema 1 (older apps ignore the new key): each program entry gets
  `"older": [{"version", "build", "file", "size", "md5", "sha256"}, …]`.

### 2. The app offers Roll Back (core/library, ui/screens/library)

- `LibraryCatalog` reads `older` into `LibraryItem.older` (same checks as the main entry).
- `LibraryManager.install(itemId, overWifi, build)`: `build` picks one of the earlier versions;
  everything else (download, checks, Wi-Fi hand-over, the check that the display comes back
  running that build) is the same install. Installing an older image needs nothing new on the
  display: the updater takes any program image (§10.3), and 1.6.0 changed nothing stored in NVS
  or the show store, so 1.5.0 reads its settings as before.
- The phone keeps the last 3 program images it downloaded (was 1), so going back to what it
  installed last works even without a network.
- The program card shows "Previous version 1.5.0" with **Roll Back** under the main button. The
  target is the newest earlier version that this display has run before (the phone remembers the
  versions each display reported), else the newest earlier version. **Other Versions** lists the
  rest. While the display sits in its updater after a program that didn't start, Roll Back goes
  over its Wi-Fi, like the other thread's rescue install.

### 3. Which program the display runs

- The phone remembers, per display, the last build it reported over Bluetooth and when.
- The Library's display section always has a **Display program** row: the live build when
  connected, otherwise "1.5.0, seen 2 hours ago"; after an install that didn't start it says so.
  Device details keep showing the live build.

## Not in this change

- Picking a version on the display itself (BOOT menu): the display holds one program slot.
- Shows keep only their newest version (they install over Bluetooth and never stop the display
  from starting).

## Not tested on hardware

The release and app logic run in CI and unit tests; a real roll back on the pocket C3 still
needs a try.
