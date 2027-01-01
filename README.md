# Deposplit — Android

The Android app, plus the Kotlin port of Shamir's Secret Sharing.

Deposplit splits a secret into *n* shares, gives each to a person you choose, and
reconstructs it from any *k*. Fewer than *k* shares reveal nothing. All cryptography happens
on the device; the relay only stores and forwards bytes it cannot read.

**Design documentation lives in the hub repository** and covers all three platforms:

- [Architecture](https://github.com/Deposplit/deposplit.com/blob/main/docs/architecture.md)
- [Protocol](https://github.com/Deposplit/deposplit.com/blob/main/docs/protocol.md)
- [Security](https://github.com/Deposplit/deposplit.com/blob/main/docs/security.md)
- [Trust model](https://github.com/Deposplit/deposplit.com/blob/main/docs/trust-model.md)
- [Lifecycles](https://github.com/Deposplit/deposplit.com/blob/main/docs/lifecycles.md)
- [Manual testing](https://github.com/Deposplit/deposplit.com/blob/main/docs/testing.md)

This README covers only what is specific to building and running the Android app.
Android-specific guidance for Claude Code is in [CLAUDE.md](CLAUDE.md).

## Requirements

- **JDK 25** (Temurin). The project targets JVM 21 bytecode but builds on 25.
- **Android Studio** for running on a device or emulator. Command-line builds work without
  it, but deployment does not.
- An AVD on **API 35 or later**, or a physical device.

Plugin and library versions are pinned in `gradle/libs.versions.toml`, Gradle's own in
`gradle/wrapper/gradle-wrapper.properties`, and the SDK levels in `app/build.gradle.kts`.

## Build and test

```bash
./gradlew test                    # JVM unit tests — no device needed (226 :hexagon, 33 :app)
./gradlew :app:lintDebug          # the four gated lint checks
./gradlew :hexagon:test           # the domain only
./gradlew :hexagon:test --tests "com.deposplit.shamir.ShamirTest"
./gradlew assembleDebug           # → app/build/outputs/apk/debug/app-debug.apk
./gradlew connectedAndroidTest    # instrumented tests — needs a device or emulator
```

`./gradlew test` and `./gradlew :app:lintDebug` are what CI runs. Most coverage is in
`:hexagon`; `:app` tests cover the files that are pure Kotlin and hand-write a wire format
— `CatalogCodec` (catalog backup), `QrPayload` and `QrFrames` (contact exchange). The rest of `:app` needs
Context, Compose or a device, and is covered by the [manual end-to-end
flows](https://github.com/Deposplit/deposplit.com/blob/main/docs/testing.md) instead.

The Gradle daemon runs on whichever JDK `JAVA_HOME` names, because nothing pins it to a
version. Android Studio has to be told separately — its Gradle JDK defaults to the bundled
JetBrains Runtime, which builds in a second daemon of its own — so point it at the `JAVA_HOME`
entry under Settings → Build, Execution, Deployment → Build Tools → Gradle. Do not reintroduce
`gradle/gradle-daemon-jvm.properties`, whatever the IDE suggests: [CLAUDE.md](CLAUDE.md)
explains what pinning the daemon broke, and how to find out which JVM actually served a build
before theorising about one.

## Modules

| Module | What | Depends on |
|---|---|---|
| `:hexagon` | The domain — pure Kotlin/JVM, no Android APIs | BouncyCastle only |
| `:app` | Adapters and UI — AGP, Compose, Keystore, HTTP | `:hexagon` |

`:hexagon` must never depend on `:app`, on AGP, or on any Android library. It is a plain
Kotlin module precisely so that an accidental Android import fails to compile rather than
quietly eroding the boundary. New domain logic goes in `hexagon/src/main/kotlin/com/deposplit/…`;
adapters and anything UI go in `app/src/main/kotlin/com/deposplit/…`.

Packages use `snake_case` to mirror the Scala relay hexagon.

## Where things live

**`:hexagon`** — `driving_ports/` (`Identity`, `ContactManagement`, `ShareManagement`,
`CatalogManagement`), `driving_adapters/` (the services implementing them, plus
`ShareEncryption`), `driven_ports/` (eleven interfaces the domain needs from the world:
`IdentityStore`, `ContactRepository`, `ContactRelinkRepository`, `ShareRepository`,
`ShareMetadataRepository`, `SecretRepository`, `KeyConflictRepository`, `ShareRelay`,
`ShareRelayResolver`, `RelaySettings`, `PurchaseRepository`), `value_objects/`, and
`shamir/Shamir.kt`.

**`:app`** — `api/` (relay client, resolver, defaults), `auth/` (Keystore-backed identity
store), `contacts/` and `shares/` (JSON-file repositories), `settings/`, `purchases/` (the
Premium entitlement), `background/` (the daily refresh and its notification), and `ui/` split by
screen: `home`, `contacts`, `deposit`, `secretdetail`, `sharedetail`, `repair`, `requests`, `qr`,
`settings`, `paywall`, `signin`, `biometric`, `reconstruction`, `theme`.

Adapters may depend on `:hexagon` ports and on Android libraries. They must never depend on
UI code.

## Pointing at a local relay

The relay URL is **not** a build-time property. `RelayDefaults.FALLBACK_BASE_URL` supplies a
single fixed fallback (`https://api.deposplit.com`), and the app resolves its actual default
at runtime through `RelaySettings`, backed by `SharedPreferences`.

Start a relay from `deposplit.com/`:

```bash
sbt run -Dconfig.file=conf/localhost.conf
```

The default relay sits behind Premium, which cannot be bought on Android yet. So set
`FAKE_PREMIUM=true` in `local.properties` and rebuild; the release build ignores that key. Then, in
the app's **Settings** screen (gear icon on Home), set the default relay to:

- `http://10.0.2.2:9000` on an emulator — the alias the emulator uses to reach your host.
  Cleartext to that host is already permitted by
  `app/src/debug/res/xml/network_security_config.xml`.
- `http://localhost:9000` on a physical device, after `adb reverse tcp:9000 tcp:9000`, which has to
  be run again after every reconnect. The `10.0.2.2` alias is emulator-only, and a LAN IP is refused
  because that file does not permit cleartext to it. The full phone setup is in
  [Manual testing](https://github.com/Deposplit/deposplit.com/blob/main/docs/testing.md#an-android-phone).

One-time per fresh install; the setting persists across restarts.

A contact may additionally carry its own `relayBaseUrl` override, which takes precedence for
that contact's traffic — see the architecture doc on Bring Your Own Relay.

## Skipping biometric during development

Emulators often have no enrolled biometric, which blocks the reconstruct flow. Add to
`local.properties`:

```
SKIP_BIOMETRIC=true
```

The reconstruct button then appears unconditionally and bypasses the biometric gate. **The
release build always enforces biometric regardless of this key.** Gradle reads
`local.properties` at sync time, so rebuild after editing.

## Localisation

English and German, in `app/src/main/res/values/strings.xml` and `values-de/`. Both must be
kept in sync.

## Continuous integration

`.github/workflows/test.yml` runs `./gradlew test` and then `./gradlew :app:lintDebug` on every
push, on pull requests targeting `main`, and weekly. No emulator or device is involved.
A second job lints the workflows with [zizmor](https://docs.zizmor.sh), and fails on any finding.
Dependabot updates Gradle dependencies and pinned action SHAs weekly, once a release is a week old.

Lint runs `checkOnly`, not the full set: `MissingTranslation`, `NewApi`, `ObsoleteSdkInt` and
`PermissionImpliesUnsupportedChromeOsHardware`, all as errors. A check outside that set cannot
fail the build, which is what keeps an AGP bump from reddening a pull request over something the
change did not touch — the reason a blanket `lintDebug` stayed out of CI for so long. The
standing advisory warnings (`PluralsCandidate`, `UnusedResources`, `UseKtx`, `GradleDependency`,
`OldTargetApi`) are deliberately outside it.

`.github/workflows/codeql.yml` runs CodeQL code scanning on the Kotlin and on the workflows, on
pushes and pull requests to `main` and weekly. It is CodeQL's *advanced setup*, because the
*default setup* could not build the app: it runs Gradle on JDK 17, the lowest the Android
Gradle plugin accepts, and lint refuses to run on a JVM older than the JVM 21 target. The two
cannot run side by side, so default setup stays off in the repository settings.

## Licence

MIT. Copyright © 2026-2027 [Squeng AG](https://www.squeng.com).

[Shamir's Secret Sharing](hexagon/src/main/kotlin/com/deposplit/shamir/Shamir.kt) is ported from
[privy-io/shamir-secret-sharing](https://github.com/privy-io/shamir-secret-sharing), Copyright 2023
Horkos, Inc., which is licensed under [Apache-2.0](LICENSES/Apache-2.0.txt).
