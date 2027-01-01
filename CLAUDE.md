# CLAUDE.md — Android

Guidance for Claude Code working in this repository. Platform-specific only; the shared
design is documented in the hub repository.

## Context, in ten lines

Deposplit splits a secret into *n* shares using Shamir's Secret Sharing, gives each to a
contact, and reconstructs it from any *k*. Fewer than *k* shares reveal nothing.

Identity is a keypair, not an account: an ML-DSA-65 pair for authenticating to the relay and
an X-Wing pair for encryption, both post-quantum and generated at first launch. Contacts
exchange public keys out of band — a QR code in person — never through a server. The relay stores and forwards
opaque ciphertext and cannot decrypt anything or learn who anybody is. Holders decrypt their
share at pickup and keep the **plaintext** locally, re-encrypting fresh to the requester's
*current* key at retrieval; that is what lets social recovery work after key loss. Retrieval
needs the holder's consent, which is the real protection — not the keypair.

Read before changing anything non-trivial:
[architecture](https://github.com/Deposplit/deposplit.com/blob/main/docs/architecture.md) ·
[protocol](https://github.com/Deposplit/deposplit.com/blob/main/docs/protocol.md) ·
[security](https://github.com/Deposplit/deposplit.com/blob/main/docs/security.md) ·
[trust model](https://github.com/Deposplit/deposplit.com/blob/main/docs/trust-model.md) ·
[lifecycles](https://github.com/Deposplit/deposplit.com/blob/main/docs/lifecycles.md) ·
[interaction](https://github.com/Deposplit/deposplit.com/blob/main/docs/interaction.md).
Open work is tracked in the hub's
[TODO.md](https://github.com/Deposplit/deposplit.com/blob/main/TODO.md).

## Toolchain traps

**Do not apply `org.jetbrains.kotlin.android`.** AGP 9.x registers the `kotlin` Gradle
extension itself; applying the Kotlin Android plugin alongside it fails with "extension
already registered". The project deliberately omits it. Two consequences:

- `kotlinOptions { }` is unavailable. Set the JVM target through
  `compileOptions { sourceCompatibility / targetCompatibility }` only — AGP propagates it
  to the Kotlin compiler.
- `kotlin.plugin.compose` **is** still required for Compose support, and does not conflict.

**Do not use `jvmToolchain(N)`.** It requires an installed JDK of exactly version N. The
host JDK here is 25 while the target is JVM 21 bytecode, so `jvmToolchain(21)` fails. Use
`compileOptions` / `java { sourceCompatibility / targetCompatibility }`.

**Plugin versions live only in the root `build.gradle.kts`**, declared `apply false` so both
modules share one resolved version. Never declare a plugin version inside
`app/build.gradle.kts` or `hexagon/build.gradle.kts`.

**Do not add `gradle/gradle-daemon-jvm.properties`.** The Android Studio scaffold generated
one pinning `toolchainVersion=21`, and it was deleted. It constrains the JVM the *daemon
process* runs on, which has nothing to do with the JVM target — `compileOptions` sets that.
`JAVA_HOME` is JDK 25 on both development machines, so the pin could never be satisfied
directly and Gradle went hunting for some other Java 21 instead. Two things followed:

- **`jlink` disappeared.** VS Code's `redhat.java` extension bundles a jlink'd Java 21 image
  that ships `javac` but no `jlink`, and its Build Server for Gradle launches daemons on it
  because `java.import.gradle.java.home` is unset by default. With a version-only pin, daemon
  reuse is judged on "is this a Java 21 daemon", not on `JAVA_HOME` — so `./gradlew` happily
  adopted VS Code's daemon, and AGP's `JdkImageTransform` shelled out to a `jlink` that was
  not there. `:app:compileDebugJavaWithJavac` failed locally while CI stayed green.
- **CI downloaded a JDK every run.** `setup-java` installs Temurin 25, which cannot satisfy a
  21 pin either, so Gradle auto-provisioned one from `api.foojay.io` on every build.

If a `jlink`, `JdkImageTransform` or "daemon JVM" failure ever appears again, find out which
JVM actually served the build before theorising — the daemon records it:

```bash
grep -m1 "start() called on daemon" ~/.gradle/daemon/*/daemon-*.out.log \
  | sed 's/.*javaHome=/javaHome=/'          # PowerShell: Select-String, same log path
```

It must name `JAVA_HOME`. If it names a `.vscode/extensions` path, VS Code launched that
daemon: set `java.import.gradle.java.home` to a full JDK in VS Code's user settings
(`~/Library/Application Support/Code/User/settings.json`, or `%APPDATA%\Code\User\settings.json`
on Windows, where the path needs doubled backslashes: `"C:\\Users\\..."`). Leave
`java.jdt.ls.java.home` alone — the bundled JRE is meant to run the language server, and that
was never the problem.

`gradle.properties` keeps `org.gradle.java.installations.auto-detect=false`. With no pin and
no `jvmToolchain(N)` nothing requests toolchain resolution, so it is inert today — but it is a
cheap guard if anyone adds one later.

**Android Studio offers to create the file for you.** Its "Daemon toolchain" notification
sells it on detecting an installed toolchain, downloading a compatible one when there is
none, and aligning the JVM the IDE and the CLI use. Decline it. The download is the CI
regression above, and the alignment is criteria-based daemon matching — the very mechanism
that let a `jlink`-less Java 21 image serve this build.

The alignment is available without it: set the IDE's **Gradle JDK** to the `JAVA_HOME` entry
(Settings → Build, Execution, Deployment → Build Tools → Gradle). Studio records that as
`gradleJvm` in `.idea/gradle.xml`, or as `java.home` in `.gradle/config.properties` where it
has migrated the project to `#GRADLE_LOCAL_JAVA_HOME`. Both are gitignored, so this is a
per-machine setting, not a repository one. "Multiple Gradle daemons might be spawned" is the
warning that says it is unset: the IDE otherwise builds on its bundled JetBrains Runtime,
which is a second daemon beside the terminal's.

The **project** JDK is a third setting again. `.idea/misc.xml`'s `jbr-25` runs the IDE's own
indexing and language level, not the build, so a complaint about it says nothing about which
JVM Gradle uses.

A running daemon caches all of this, so after changing anything in this area run
`./gradlew --stop` (`.\gradlew.bat --stop`) once before believing the result.

Plugin and library versions are pinned in `gradle/libs.versions.toml`, Gradle's own in
`gradle/wrapper/gradle-wrapper.properties`, and the SDK levels in `app/build.gradle.kts`. Read them
there, and do not copy the numbers into this file or the README: Dependabot updates the pins, not
the prose.

## Module boundary

| Module | What | Plugins |
|---|---|---|
| `:hexagon` | The domain. Pure Kotlin/JVM. | `kotlin-jvm` only |
| `:app` | Adapters and UI. | AGP + Compose |

`:hexagon` must not depend on `:app`, on AGP, or on any Android library. Its only dependency
is BouncyCastle. An accidental Android import is a compile error, which is the whole point.

New domain logic goes in `hexagon/src/{main,test}/kotlin/com/deposplit/…`; adapters and
anything UI go in `app/src/main/kotlin/com/deposplit/…`. Adapters may depend on `:hexagon`
ports and on Android libraries, and must **never** depend on UI code.

Packages use `snake_case` (`driving_ports`, `driven_ports`, `driving_adapters`,
`value_objects`) to mirror the Scala relay hexagon, so the two read the same way.

## Why minSdk is 35

35 is a choice, not a floor forced by the code. Deposplit is pre-launch, so there are no users
to strand, and building against current devices costs nothing today — while lowering later is
the easy direction if the install base ever argues for it.

There *is* a hard floor further down, and it is 29. Each of these buys something the app relies
on, so nothing may go below it:

| API | Feature | Why it matters |
|---|---|---|
| 28 | `BiometricPrompt` (native) | Gates secret reconstruction |
| 28 | StrongBox Keymaster | Keys in a dedicated security chip, not just the TEE |
| 28 | Cleartext traffic off by default | No accidental plaintext to the relay |
| 29 | Scoped Storage | Needed for file-based secret input |
| 29 | TLS 1.3 by default | Baseline transport security |

`BiometricPrompt` and StrongBox still need **runtime** capability checks whatever `minSdk` says:
`BiometricManager.canAuthenticate()`, and `setIsStrongBoxBacked(true)` can throw
`StrongBoxUnavailableException` on hardware that lacks it. Those are questions about the device,
not about the platform version, so raising `minSdk` never retires them.

Version checks are a different matter, and there are none left: `grep -rn "Build.VERSION" app/src`
returns nothing. Lowering `minSdk` again means bringing back the guards that went with the raise
— chiefly biometric-only authentication below API 30, where `BIOMETRIC_STRONG | DEVICE_CREDENTIAL`
is unsupported and the prompt therefore needs a negative button of its own. `ObsoleteSdkInt` is
in the lint gate to keep dead ones from accumulating again.

## Platform decisions worth preserving

- **No native crypto libraries.** All crypto is `org.bouncycastle:bcprov-jdk18on` — no
  lazysodium, no JNA, no `.so` files beyond what AndroidX already packages. BouncyCastle is
  pure JVM, so it works on every emulator ABI with no extra configuration.
- **Private keys live in the Android Keystore**, wrapped with AES-256-GCM under the
  `deposplit_master` alias, and never leave the device as raw key material. `previous_dec_key`
  holds the key-agreement key displaced by the last rotation, kept one generation under the same
  wrapping so a share sealed before the rotation can still be opened at pickup.
- **Session state is plain `SharedPreferences`** — just an "is registered" flag. Do **not**
  add `EncryptedSharedPreferences`; `security-crypto` is deliberately not a dependency, and
  adding it needs a concrete reason, because the sensitive material is already in Keystore.
- **Held shares live in `filesDir/shares.json`**, keyed by share id, with the share itself as
  standard base64. The sender is referenced by `contactId` — a stable local UUID — and never
  by key, so a record survives the sender rotating their keys.
- **Every box is BouncyCastle's `HPKE`**, base mode with `kem_X_WING`, `kdf_HKDF_SHA256`
  and `aead_CHACHA20_POLY1305`: sealed with a fresh encapsulation that the sender cannot undo, so
  only the recipient opens it — never the device that sealed it. The `info` is `deposplit-share`
  for shares and `deposplit-label` for labels, so a label box and a share box never share a key.
  Opening needs only this device's own decKey.
- **Box wire format is `suiteTag(1) || enc(1120) || ciphertext+tag`** — the suite tag (`3`), then the
  encapsulated key `seal` returns second, then the ciphertext it returns first. The leading tag is
  easy to forget when hand-checking bytes.
- **`signKey` and `decKey` are 32-byte seeds**, which BouncyCastle expands on use. Signing is hedged,
  through `ParametersWithRandom`, so two signatures over the same bytes differ.
- **My QR code is a loop of codes**, split and put back together by `ui/qr/QrFrames.kt`. iOS and phon
  split a payload into the very same frames, and a shared vector in the three suites holds them to it.
- **Catalog backup uses the Storage Access Framework** — `CreateDocument` to export,
  `OpenDocument` to import.
- **All UI is Jetpack Compose.** No XML layouts.
- **Icons are Material Symbols, Rounded, unfilled** (weight 400, grade 0, optical size 24), one
  vector drawable each in `res/drawable/ic_<name>.xml`, drawn with
  `Icon(painterResource(R.drawable.ic_<name>), …)`. There is no icon library:
  `material-icons-extended` holds only the retired Material Icons set, and with minification off
  the release build shipped all of it. Take a new icon from
  `https://raw.githubusercontent.com/google/material-design-icons/master/symbols/android/<name>/materialsymbolsrounded/<name>_24px.xml`
  as it is — Google's own Android export, `autoMirrored` already set on directional icons — so it
  matches the rest. An icon passed around as a value is a `@DrawableRes Int`, not a `Painter`.
- **Colours are the launcher icon's, not the wallpaper's.** `ui/theme/Color.kt` sets every
  Material 3 role, generated from the icon's accent `#3EB2BE` with its neutrals keyed on the
  icon's ink `#191C22`. Regenerate it rather than nudging single values. Dynamic colour is off
  on purpose, because `primary` carries meaning (the High verification badge, retrieval
  requests), and `tertiary` is the warm colour of the caution and staleness labels. The
  semantic error red stays Material's own. Fonts are the system's.
- **One WorkManager job, `custody-refresh`**, defined in `background/`. It runs `syncInbox()`
  daily so that heartbeats and pickups do not wait for somebody to open the app. WorkManager
  self-initialises through `androidx.startup`, so it needs no `Configuration.Provider` and no
  manifest entry — and it is the only scheduled work in the app, so a second one arriving is
  worth questioning.
- **One notification, and it names nobody.** `background/RequestNotifier` posts a single sentence
  when a retrieval is waiting: no contact name, no label, no count. A pending removal posts
  nothing at all. `POST_NOTIFICATIONS` is asked for the first time this device holds a share,
  never at launch.

> **`CatalogCodec.kt` is a trap, now guarded.** It hand-writes the catalog's wire DTO rather
> than serialising the domain type, so **every new field on `Contact`, `Secret` or
> `ShareMetadata` must be added there by hand** or it is silently dropped on export/import.
> Kotlin's `copy()` protects the rest of the codebase from this class of bug; this file is the
> exception. Six fields had already been lost this way before `CatalogCodecTest` was written.
>
> That test now derives its expectation from the domain types by reflection, so a forgotten
> field fails by name. Note why it cannot simply compare whole objects: `Contact.equals`
> compares `id` alone, so a naive round-trip assertion passes even when every other field has
> been dropped.

## Navigation

`NavHost` routes: `sign_in`, `home`, `contacts`, `add_contact`,
`relink_contact/{contactId}`, `deposit`, `share_detail`, `repair/{secretId}`, `qr_display`,
`qr_scan`, `settings`, `paywall`.

## Dev conveniences

**`SKIP_BIOMETRIC`** — emulators often have no enrolled biometric, which blocks the
reconstruct flow. Set `SKIP_BIOMETRIC=true` in `local.properties`; the reconstruct button
then appears unconditionally and bypasses `BiometricGate`. **Release always enforces
biometric regardless.** Gradle reads `local.properties` at sync time, so rebuild after
editing.

**Local relay** — not a compile-time constant. `RelayDefaults.FALLBACK_BASE_URL` is a fixed
fallback; the actual default is a runtime setting (`SharedPreferencesRelaySettings`, stored
in the same `"deposplit"` preferences file as the identity flag). Point a debug build at a
local relay from the in-app **Settings** screen: `http://10.0.2.2:9000` on an emulator
(cleartext to that host is allowed by `app/src/debug/res/xml/network_security_config.xml`),
or `http://localhost:9000` on a phone after `adb reverse tcp:9000 tcp:9000`, which that file
allows too. The full phone setup is in `deposplit.com/docs/testing.md`.

**`FAKE_PREMIUM`** — the Settings relay editor sits behind `isPremium()`, so without this
there is no way to point a debug build at a local relay. Set `FAKE_PREMIUM=true` in
`local.properties`; `SharedPreferencesPurchaseRepository` then reports Premium regardless of
what is stored. **Release is hard-coded false**, exactly as `SKIP_BIOMETRIC` is.

It exists because Android has no local equivalent of Xcode's StoreKit configuration file.
Google Play Billing talks to the Play Store app and has no offline mode: a single test
purchase needs a Play Console entry for `com.deposplit`, an active product, a build on at
least the internal track, and a registered license tester — and Google scopes testing to
hardware devices, with the emulator's purchase flow unreliable even on a Play system image.
iOS therefore has no counterpart to this flag and does not need one.

## Build and test

```bash
./gradlew test                    # JVM unit tests (226 in :hexagon, 33 in :app) — what CI runs
./gradlew :app:lintDebug          # the four gated lint checks — also what CI runs
./gradlew :hexagon:test           # domain only
./gradlew :hexagon:test --tests "com.deposplit.shamir.ShamirTest"
./gradlew assembleDebug           # → app/build/outputs/apk/debug/app-debug.apk
./gradlew connectedAndroidTest    # needs a device or emulator
```

`:hexagon` tests use `kotlin.test` on a JUnit 4 backend. `:app` tests use **plain JUnit 4**
instead — `kotlin("test")` is unavailable there, because `:app` deliberately does not apply
the Kotlin plugin (see the AGP 9 note above).

`:app` tests cover the files that are pure Kotlin and hand-write a wire format:
`CatalogCodec`, `QrPayload` and `QrFrames`. Everything else in `:app` needs Context, Compose or a device
and is covered by the manual end-to-end flows instead. Deploying to a device needs Android
Studio or `adb install`.

Manual end-to-end flows are in the hub's
[testing.md](https://github.com/Deposplit/deposplit.com/blob/main/docs/testing.md).

## House style

- Match the surrounding code. Value objects are `data class`es; ports are interfaces named
  for the capability, not the implementation.
- Strings are localised in `values/strings.xml` and `values-de/strings.xml`. Keep both in
  sync — an untranslated string is a bug, not a TODO.
- Line endings are CRLF; `core.autocrlf` handles conversion, so do not hand-convert.
- Every source file we create or change carries the MIT licence header, worded as in
  `hexagon/src/test/kotlin/com/deposplit/value_objects/PayloadCanonicalVectorTest.kt`, with the
  line `Copyright (c) 2026-2027 Squeng AG`. Add the header where it is missing, and move an older
  line's end year to the current one. Do it to the files being changed anyway, not as a sweep.
  Build scripts, configuration and resources go without.
- Do not reference work items by number in comments. Say what the code does and why.
- Changes to shared concepts — ports, value objects, canonical byte constructions — should
  land on iOS and the relay too. `PayloadCanonical` in particular is **append-only**, and its
  cross-platform vector tests must be updated in lockstep.
