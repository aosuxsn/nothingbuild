# Dex + runtime protection for WZH 2 APK

Same situation as ANDROID_SETUP_AAPT2.md: this zip only has the Dart side, so the two edits
below need to go into files that live in your real repo. android/app/proguard-rules.pro is
already added in this zip.

## 1. Where your logic actually lives, and what each fix covers

A Flutter release APK has two separate "halves" that get reverse-engineered differently:

| Half | What's in it | What protects it |
|---|---|---|
| `classes.dex` | MainActivity, plugin glue (Firebase, Supabase, file picker, ...) | R8/ProGuard (`minifyEnabled`), step 2 below |
| `libapp.so` | **All your real Dart logic** -- every screen, every `lib/*.dart` file | `--obfuscate` (step 3), NOT R8 |

People decompiling `classes.dex` mostly just get plugin boilerplate. If someone pulled out your
actual app behavior, it was almost certainly read out of `libapp.so` (with `strings`, or a tool
like Blutter) because it wasn't built with `--obfuscate` -- that's the bigger of the two gaps.

Neither of these makes the app unbreakable. The real goal is to make a clone/steal take real
effort instead of five minutes, and to make your anti-clone checks (AppIntegrity, AppProof -- both
already in this project) actually matter, since those can't be bypassed just by reading strings.

## 2. android/app/build.gradle (or build.gradle.kts)

In the `android { buildTypes { release { ... } } }` block, add:

```groovy
release {
    ...
    minifyEnabled true
    shrinkResources true
    proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'
}
```

Kotlin DSL equivalent:
```kotlin
release {
    isMinifyEnabled = true
    isShrinkResources = true
    proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
}
```

`proguard-rules.pro` is already added in this zip at `android/app/proguard-rules.pro`, with your
real package (`com.wzh.builder`) filled in. If `applicationId` in `android/app/build.gradle` ever
differs from the manifest `package` (e.g. you add a `.debug`/`.dev` suffix for other build types),
keep this file matching whichever one `MainActivity` actually lives under.

## 3. Your build command (wherever CI builds the release APK)

Change:
```
flutter build apk --release
```
to:
```
flutter build apk --release --obfuscate --split-debug-info=build/symbols
```

`--obfuscate` strips/renames the Dart symbol names baked into `libapp.so` -- this is the fix for
"someone read my logic out of the compiled app."

**Important:** `build/symbols` is what lets you turn a future crash's obfuscated stack trace back
into real file/line info (`flutter symbolize`). Don't throw it away and don't commit it to a
public repo -- upload it as a private CI artifact per release, or it's useless to you later and
possibly a map back to your obfuscation for anyone who gets hold of it.

## 4. What this does and doesn't fix

- Fixes: casual decompiling (jadx/apktool on `classes.dex`, `strings` on `libapp.so`).
- Doesn't fix: a determined attacker with a disassembler and time. `AppIntegrity` (signature check)
  and `AppProof` (server-side code fingerprint) are what actually stop a re-signed clone from being
  useful, because those checks happen against your build server, not just inside the APK. Keep
  those as the real line of defense; treat everything above as raising the cost of getting there.
