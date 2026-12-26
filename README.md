# NanoKernel Mobile

NanoKernel Mobile is a sandboxed Mini-App container runtime and secure native bridge for Android super-app developers.

[![CI](https://github.com/huyvubui1609/nanokernel_mobile/actions/workflows/ci.yml/badge.svg)](https://github.com/huyvubui1609/nanokernel_mobile/actions/workflows/ci.yml)
[![Android API](https://img.shields.io/badge/API-26%2B-brightgreen.svg?style=flat)](https://developer.android.com/guide/topics/manifest/uses-sdk-element)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0%2B-blue.svg)](https://kotlinlang.org)
[![License](https://img.shields.io/badge/License-PolyForm%20Noncommercial%201.0.0-orange.svg)](LICENSE)

## Demo

<table>
  <tr>
    <td width="33%">
      <img src="docs/verification/phase4/s24-dark-launcher.png" alt="Dark launcher showing installed Mini-Apps" width="300">
    </td>
    <td width="33%">
      <img src="docs/verification/phase4/s24-consent-sheet-armed.png" alt="Permission consent sheet" width="300">
    </td>
    <td width="33%">
      <img src="docs/verification/phase4/pixel9-dark-ticket.png" alt="Coffee Express ticket in dark theme" width="300">
    </td>
  </tr>
  <tr>
    <td align="center">Dark launcher</td>
    <td align="center">Consent sheet</td>
    <td align="center">Dark Mini-App</td>
  </tr>
</table>

Screens and verification results are from [`docs/verification/phase4.md`](docs/verification/phase4.md).

## Highlights

- Each Mini-App runs on `https://{label}.internal/`, where `label` is derived from its app ID. Cookie and storage isolation is covered by [`CookieIsolationTest`](nanokernel-core/src/androidTest/kotlin/io/nanokernel/core/CookieIsolationTest.kt).
- Ed25519-signed `.nap` packages are verified in memory before extraction. Package tests cover signature rejection, Zip Slip paths, and private `0700` extraction directories; the implementation and limits are documented in [`SDD.md`](SDD.md).
- The native bridge dispatches JSON-RPC 2.0 actions through a pre-registered handler map without reflection. Native work measured a p50 of 2.602 ms and end-to-end JS round trips assert a p50 below 8 ms on the Xiaomi 2412DPC0AG in [`phase4.md`](docs/verification/phase4.md).
- Permission-sensitive actions pass the manifest declaration check, a host consent sheet, and the Android runtime permission check. Location and secure storage are implemented; see [`SDD.md`](SDD.md) and [`phase4.md`](docs/verification/phase4.md).
- The container pool holds at most three Mini-Apps and evicts least-recently-used entries under memory pressure through `onTrimMemory`; the pool behavior is specified in [`SDD.md`](SDD.md).
- Real-device runs cover Android 10, 11, 13, 14, and 16 across five BrowserStack devices, plus a local Xiaomi 2412DPC0AG run on Android 16. The device counts and results are recorded in [`phase4.md`](docs/verification/phase4.md).

## Architecture

```text
nanokernel_mobile/
├── app/                          # Host super-app, launcher, consent UI and integration tests
├── nanokernel-core/              # Package lifecycle, virtual origin loader, lifecycle and LRU pool
├── nanokernel-bridge/            # JSON-RPC router, transports and bridge JavaScript runtime
├── nanokernel-security/          # Signature verification, permission broker and secure storage
├── samples/
│   ├── coffee-shop/              # Coffee Express demo Mini-App
│   └── hello/                    # Hello demo Mini-App
├── tooling/nanopack/             # Node.js/TypeScript .nap build and signing CLI
├── docs/verification/            # Device runs, captures and verification records
├── gradle/
│   └── libs.versions.toml        # Shared dependency and plugin versions
├── BRD.md                        # Business requirements
└── SDD.md                        # Technical specification
```

## Quick Start

Windows:

```powershell
.\gradlew.bat assembleDebug
.\gradlew.bat test lint
```

macOS or Linux:

```bash
./gradlew assembleDebug
./gradlew test lint
```

The Android modules require JDK 17 and use `compileSdk 35`, `targetSdk 35`, and `minSdk 26`.

Nanopack requires Node.js 20 or newer:

```powershell
cd tooling\nanopack
npm ci
npm test
npm run build
node dist\cli.js --help
```

## Status

Milestones `v0.1.0` through `v0.4.1` are complete. The current release package is a debug APK for the sample host and the Coffee Express and Hello Mini-Apps.

Not implemented:

- Camera and biometrics handlers.
- FR-PKG-04 differential package updates.
- FR-BRG-03 sensor-specific continuous streams.

Open verification items and the last real-device evidence are listed in [`docs/verification/phase4.md`](docs/verification/phase4.md).

## License

NanoKernel Mobile is source-available under the [PolyForm Noncommercial License 1.0.0](LICENSE). Commercial use requires explicit licensing. Noncommercial, educational, and individual research uses remain subject to the license terms.

Full requirements and design details are in [BRD.md](BRD.md) and [SDD.md](SDD.md).
