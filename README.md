# NanoKernel Mobile ⚡
> **Open-Source Sandboxed Mini-App Container Runtime & Secure Native Bridge for Android Super-Apps**

[![Android API](https://img.shields.io/badge/API-26%2B-brightgreen.svg?style=flat)](https://android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0%2B-blue.svg)](https://kotlinlang.org)
[![Spec](https://img.shields.io/badge/Spec-W3C%20MiniApp-orange.svg)](https://www.w3.org/TR/mini-app-white-paper/)
[![Security](https://img.shields.io/badge/Sandbox-Ed25519%20%7C%20Chromium-purple.svg)](https://developer.android.com/privacy-and-security)
[![License](https://img.shields.io/badge/License-PolyForm%20Noncommercial-orange.svg)](LICENSE)

---

## 📖 Overview
**NanoKernel Mobile** is an ultra-lightweight (< 850 KB), zero-reflection Mini-App Container Engine and Secure Native Bridge for Android. It transforms any standard mobile application into an extensible Super-App, enabling decoupled micro-frontends (React, Vue, Svelte, HTML5) to run dynamically with native-level performance and hardware protection:

1. **Package Lifecycle & Offline Execution (`:nanokernel-core`):** Ed25519 cryptographic package validation for `.nap` (Nano-App Package) archives, zero-network virtual origin asset loading (one origin per Mini-App, `https://{label}.nanokernel.internal/`), and LRU background memory eviction.
2. **High-Throughput Native Bridge (`:nanokernel-bridge`):** Zero-reflection JSON-RPC 2.0 message broker between Web/JS and Kotlin Coroutines, providing sub-5ms round-trip latency.
3. **Sandboxed Permission Broker (`:nanokernel-security`):** Granular runtime capability gating for Camera, Location, Storage, and Biometric authentication based on declared `app.json` manifests.
4. **Developer Tooling (`tooling/nanopack/`):** Node.js CLI to validate, bundle, and sign Mini-App web assets into production-ready `.nap` bundles.

Full business requirements and technical specifications are documented in [BRD.md](BRD.md).

---

## 🏗️ Architecture & Modules
```
nanokernel_mobile/
├── app/                          # Sample Super-App Host Application
├── nanokernel-core/              # Package manager, virtual origin loader, lifecycle & LRU pool
├── nanokernel-bridge/            # Zero-reflection JSON-RPC 2.0 router & async workers
├── nanokernel-security/          # Ed25519 signature validator & dynamic permission broker
├── tooling/
│   └── nanopack/                 # Mini-App bundler & signing CLI (Node.js/TypeScript)
└── gradle/
    └── libs.versions.toml        # Gradle Version Catalog
```

---

## 🚀 Quick Start
Open `nanokernel_mobile` in **Android Studio** (Koala or newer) with JDK 17+ installed.
```bash
./gradlew assembleDebug
```
