# Business Requirements Document (BRD) & Technical Specification

## Project: NanoKernel Mobile
**Open-Source Sandboxed Mini-App Container Runtime & Secure Native Bridge Engine for Android Super-Apps**

---

### Document Control & Metadata
- **Project Identifier:** `NANOKERNEL-MOBILE-V1`
- **Document Version:** 1.0.0
- **Classification:** Public Open-Source Architectural Blueprint & System Specification
- **License:** PolyForm Noncommercial License 1.0.0
- **Target Audience:** Open-Source Community, Super-App Platform Architects, Core Android Engineers, Micro-Frontend Developers, Mobile Security Practitioners
- **Scope:** Native Android Container Engine (`:nanokernel:core`), Secure IPC Native Bridge, Sandboxed Web/JS Execution Runtime, Packaging CLI & Developer Harness

---

## 1. Executive Summary & Problem Statement

### 1.1 The Industry & Community Problem
Modern consumer and enterprise mobile platforms (financial super-apps, digital telecommunications, smart city portals, and multi-tenant retail networks) face critical architectural and operational scalability ceilings:

1. **Monolithic Release Bottlenecks:** As engineering organizations scale to dozens of independent feature teams and external third-party partners, shipping code through a single monolithic APK/AAB requires rigid release trains, cumbersome regression cycles, and frequent app store review delays.
2. **Prohibitive Binary Size & Memory Overhead:** Embedding heavyweight dynamic runtimes (such as bundled Flutter or React Native engines per feature) incurs massive binary bloat (+25MB to +40MB per framework instance) and excessive RAM consumption, triggering Out-Of-Memory (OOM) crashes on low-to-mid-tier Android devices.
3. **Severe Security & Sandboxing Risks:** Permitting dynamic code execution at runtime introduces critical attack vectors, including cross-site scripting (XSS), arbitrary native API execution, unauthorized access to device sensors (Camera, GPS, Biometrics), and token interception in the client application.
4. **Proprietary Vendor Lock-In:** Mainstream super-app container frameworks (e.g., WeChat Mini-Program, Finogeeks) are closed-source, commercially restrictive, and bind developers to proprietary cloud distribution services.

### 1.2 The NanoKernel Vision
**NanoKernel Mobile** is an open-source, ultra-lightweight, zero-reflection Mini-App Container Engine and Secure Native Bridge for Android. It enables any standard Android application to dynamically host, sandbox, execute, and manage decoupled, web-standard micro-frontends (Mini-Apps built with React, Vue, Svelte, or vanilla JS/HTML5) with native-level performance and hardware protection.

```mermaid
flowchart TD
    subgraph HostApp["Host Super-App (Android Native / Kotlin)"]
        HostUI["Host Navigation Bar & Tab Bar"]
        Kernel["NanoKernel Engine (:nanokernel:core)"]
    end

    subgraph DevTooling["Developer Tooling & Distribution (Windows / Web)"]
        CLI["nanopack CLI (Bundler & Signer)"]
        WebServer["Local / Static Package Repository (.nap)"]
        CLI --> WebServer
    end

    subgraph PackageManagement["1. Package & Asset Pipeline"]
        Downloader["Differential Package Fetcher"]
        Verifier["Ed25519 / SHA-256 Signature Verifier"]
        Decryption["Secure Storage Unpacker & Cache"]
    end

    subgraph IsolationRuntime["2. Sandboxed Execution Runtime"]
        WebViewSandbox["Hardened Isolated Android WebView"]
        CSP["Content Security Policy Enforcer"]
        PermBroker["Dynamic Permission Broker (Camera, GPS, Keystore)"]
    end

    subgraph BridgeEngine["3. High-Throughput Native Bridge"]
        MsgRouter["Zero-Reflection Type-Safe Router"]
        NativeDispatcher["Coroutines Async Worker (Dispatchers.Default)"]
        EventBus["Bidirectional Event Channel (StateFlow)"]
    end

    WebServer -.-> Downloader
    Kernel --> PackageManagement
    PackageManagement --> IsolationRuntime
    IsolationRuntime <--> BridgeEngine
    BridgeEngine <--> HostUI
```

---

## 2. Target Beneficiaries & Value Proposition

- **For Open-Source Developers & Students:** A zero-cost, transparent laboratory to master low-level Super-App containerization, IPC message passing, WebView security hardening, and dynamic module loading without proprietary SDKs.
- **For Enterprise Platform Teams:** An extensible, high-performance foundation to decouple monolithic mobile codebases into modular, independently deployable micro-frontends.
- **For Independent Mini-App Authors:** The freedom to write standard web technologies (HTML5, Tailwind, React, TypeScript) and run them inside a native mobile host with access to device hardware through a secure, structured bridge.

---

## 3. Technology Stack & Architectural Standards

The architectural design strictly adheres to official engineering best practices established by **Google (Android Modern Architecture, AndroidX WebKit, Kotlin Coroutines)**, **W3C (MiniApp Standards: Packaging, Manifest, and Lifecycle)**, and **Chromium / OWASP Mobile Security Standards**:

| Layer / Subsystem | Technology Choice | Architectural Standard & Rationale |
| :--- | :--- | :--- |
| **Host Language** | Kotlin 2.0+ | Official Google standard; expressive type safety, zero runtime overhead, coroutine-native. |
| **Container Engine** | AndroidX WebKit & Chromium Sandbox | Exploits native OS-level process isolation and multi-process rendering; avoids bundling heavy third-party runtimes. |
| **Concurrency Model** | Kotlin Coroutines & Flow | Asynchronous bridge execution isolated on `Dispatchers.Default` / `Dispatchers.IO` to ensure 60 FPS on the UI thread. |
| **Packaging Specification** | W3C MiniApp Package Spec (`.nap`) | Compressed archive containing manifest, signed digest, HTML/JS/CSS assets, and icon resources. |
| **Package Cryptography** | Ed25519 & SHA-256 Digest | Asymmetric digital signature verification guaranteeing package authenticity and tamper detection prior to execution. |
| **Native Bridge Protocol** | JSON-RPC 2.0 compliant over `@JavascriptInterface` | Standardized, structured request/response framing with explicit error domain mapping and zero reflection. |
| **Developer CLI** | Node.js / TypeScript CLI (`nanopack`) | Cross-platform developer utility running on Windows, macOS, and Linux to validate, bundle, and sign Mini-App packages. |

---

## 4. Functional Requirements (FR)

### 4.1 Subsystem 1: Package Lifecycle, Integrity & Differential Caching
- **FR-PKG-01: Cryptographic Package Verification:** The engine must reject any Mini-App package (`.nap`) whose SHA-256 manifest hash fails Ed25519 signature validation against pre-configured public keys before writing any bytes to the filesystem.
- **FR-PKG-02: Isolated Sandbox Extraction:** Extracted assets (HTML, JS, CSS, images) must be stored strictly within the application's internal private storage (`context.filesDir/nanokernel/apps/{appId}/{version}/`) with restricted POSIX file permissions (`0700`).
- **FR-PKG-03: Zero-Network Offline Execution:** Once verified and unpacked, the Mini-App must load and execute completely offline without requiring an active network connection, utilizing a custom `WebViewAssetLoader` / `shouldInterceptRequest` handler to serve assets strictly from memory/local storage over a secure per-app virtual origin (`https://{label}.nanokernel.internal/`, `label` = first 32 hex of SHA-256(appId)).
- **FR-PKG-04: Differential Version Update:** The package manager must compare semver version tags and download only altered asset chunks when upgrading an existing installed Mini-App.

### 4.2 Subsystem 2: Sandboxed Execution & Dynamic Permission Broker
- **FR-SEC-01: Secure Virtual Origin Isolation:** Mini-Apps must never be loaded using `file:///` schemes. All traffic must be intercepted and served via a dedicated internal origin per Mini-App (`https://{label}.nanokernel.internal/`), enforcing same-origin policy (SOP) across distinct Mini-App instances so DOM storage and cookies are never shared.
- **FR-SEC-02: Granular Runtime Permission Broker:** Any Mini-App invocation of privileged native services (e.g., `Device.getLocation`, `Camera.scanQR`, `Storage.setSecureKey`) must pass through a strict Policy Gate:
  1. The permission must be pre-declared in the Mini-App's `app.json` manifest.
  2. The Host user must explicitly grant consent via a native Android bottom-sheet prompt.
  3. The permission decision must be cached per-app and revocable by the user at any time.
- **FR-SEC-03: DOM Storage & Cookie Isolation:** LocalStorage, IndexedDB, and cookies must be scoped exclusively to `{appId}` to prevent cross-mini-app data leakage.

### 4.3 Subsystem 3: Zero-Reflection Native Bridge Engine
- **FR-BRG-01: Structured RPC Request/Response Framing:** Communication between the JS sandbox and Android Native must follow a deterministic JSON-RPC 2.0 structure:
  ```json
  // Mini-App to Native:
  { "id": "req-1024", "action": "Device.getBatteryLevel", "params": {} }
  // Native to Mini-App Callback:
  { "id": "req-1024", "result": { "level": 84, "isCharging": true }, "error": null }
  ```
- **FR-BRG-02: Sub-5ms Round-Trip Latency:** Native bridge dispatching must eliminate all Java/Kotlin reflection. Method routing must utilize pre-compiled hash maps mapping action strings directly to concrete `BridgeHandler` lambdas.
- **FR-BRG-03: Bidirectional Streaming Events:** The bridge must support continuous event streaming (e.g., accelerometer telemetry, location tracking, network status changes) via a registered event listener token.

### 4.4 Subsystem 4: Mini-App Lifecycle & Resource Watchdog
- **FR-LIF-01: Deterministic Lifecycle Synchronization:** The container must translate Android Activity/Fragment lifecycle events directly into Mini-App DOM/JS events: `onAppLaunch`, `onAppShow`, `onAppHide`, and `onAppTerminate`.
- **FR-LIF-02: LRU Background Memory Eviction:** The container must manage an in-memory pool of running Mini-App instances. When system memory pressure reaches `TRIM_MEMORY_RUNNING_CRITICAL`, backgrounded (hidden) Mini-Apps must be saved to disk and destroyed in Least-Recently-Used (LRU) order to prevent Host app crash.

---

## 5. Non-Functional Requirements (NFR)

```
┌────────────────────────────────────────────────────────────────────────┐
│                   NANOKERNEL MOBILE - PERFORMANCE BUDGETS              │
├───────────────────────────────────┬────────────────────────────────────┤
│ Metric                            │ Strict Budget Target               │
├───────────────────────────────────┼────────────────────────────────────┤
│ Engine Binary Size Overhead       │ < 850 KB (Added to Host APK)       │
│ Cold Start Time (Package to First Paint)| < 250 ms (Cached on device)   │
│ Bridge Round-Trip Latency         │ < 5 ms for synchronous RPC payload │
│ Active Heap Memory per Mini-App   │ < 18 MB baseline RAM allocation    │
│ Zero Reflection Overhead          │ 100% Type-Safe Map Dispatching     │
│ Supported Android OS Versions     │ API 26 (Android 8.0) to API 35+    │
└───────────────────────────────────┴────────────────────────────────────┘
```

---

## 6. Detailed System Architecture & Sequence Flows

### 6.1 Package Launch & Verification Flow

```mermaid
sequenceDiagram
    autonumber
    participant User as Host App User
    participant Host as Host UI Controller
    participant Engine as NanoKernel Engine
    participant Verifier as Crypto Verifier
    participant Sandbox as Hardened WebView
    participant Bridge as Native Bridge Router

    User->>Host: Tap "Order Coffee" Mini-App
    Host->>Engine: launchMiniApp(appId: "coffee-shop", pkgUrl)
    
    alt Not in Local Cache
        Engine->>Engine: Fetch coffee-shop.nap
    end
    
    Engine->>Verifier: Verify Ed25519 Signature against Manifest
    alt Verification Failed
        Verifier-->>Engine: SignatureMismatchException
        Engine-->>Host: LaunchError.TamperedPackage
    else Verification Success
        Verifier-->>Engine: Package Validated
        Engine->>Engine: Extract Assets to Internal Storage (POSIX 0700)
        Engine->>Sandbox: Initialize Process & Inject Bridge Hooks
        Sandbox->>Engine: Request Asset (https://{label}.nanokernel.internal/index.html)
        Engine-->>Sandbox: Serve Decrypted Byte Stream from Storage
        Sandbox->>Bridge: Notify 'onAppLaunch' Ready
        Bridge-->>Host: Render Mini-App Viewport
    end
```

### 6.2 Native Bridge Invocation Flow (e.g., Biometric Payment)

```mermaid
sequenceDiagram
    autonumber
    participant JS as Mini-App JavaScript Code
    participant Bridge as NanoKernel Bridge (C/C++ & Kotlin)
    participant Broker as Permission Broker
    participant Native as Android Native BiometricPrompt
    
    JS->>Bridge: NanoKernel.invoke("Auth.requestBiometrics", { reason: "Confirm 50,000 VND" })
    Bridge->>Broker: Check Permission ("scope.biometrics") in app.json
    
    alt Permission Not Declared
        Broker-->>Bridge: PermissionDenied (Unauthorized Scope)
        Bridge-->>JS: ErrorCallback (Code 403: Scope Not Declared)
    else Permission Approved
        Broker->>Native: Show BiometricPrompt Dialog
        Native->>User: Scan Fingerprint / Face
        User-->>Native: Biometric Verified Success
        Native-->>Bridge: CryptoObject Signature Success
        Bridge-->>JS: Resolve Promise ({ success: true, token: "sig_abc..." })
    end
```

---

## 7. Developer Experience & Available Hardware Validation

The entire system is planned to run and validate **100% on the user's available hardware**:

1. **Android Phone (Physical Device):**
   - Hosts the `NanoKernel Super-App Sample`.
   - Tests hardware-accelerated WebView rendering, multi-touch responsiveness, native camera QR scanning, and hardware biometric authentication.
2. **Windows PC (Development Workstation):**
   - Runs Android Studio Koala / Ladybug for compiling `:nanokernel:core` and `:app`.
   - Runs the `nanopack` Node.js CLI tool to compile a sample React/Tailwind mini-app, sign it with an Ed25519 private key, and produce `sample-app.nap`.
   - Serves local packages over HTTP/LAN using a simple static server (e.g., `npx serve`).
3. **Web Browser (Chrome / Edge on Windows):**
   - Serves as the interactive Mini-App Simulator and visual packaging inspector for developers to preview their UI before bundling.

---

## 8. Implementation Milestones & Roadmap

- **Milestone 1 (Sprint 1 - Foundation & Cryptographic Packaging):**
  - Project scaffolding with Gradle Version Catalogs (`:nanokernel:core`, `:nanokernel:bridge`, `:app`).
  - Implementation of `.nap` package structure, Zip extraction, and Ed25519 signature validator.
  - Custom `WebViewAssetLoader` serving assets over the per-app origin `https://{label}.nanokernel.internal/`.
- **Milestone 2 (Sprint 2 - Zero-Reflection Native Bridge Engine):**
  - Android `@JavascriptInterface` protocol handler with JSON-RPC 2.0 framing.
  - Type-safe, non-reflective action router with asynchronous Coroutine dispatching.
  - Core native service providers: Storage, Device Info, Network Status, and Navigation Control.
- **Milestone 3 (Sprint 3 - Sandboxing, Permission Broker & Lifecycle):**
  - Manifest parser (`app.json`) and dynamic permission modal bottom sheet.
  - Lifecycle state synchronization (`onAppShow`, `onAppHide`, `onAppDestroy`).
  - In-memory LRU pool with memory pressure evictions.
- **Milestone 4 (Sprint 4 - Developer Tooling & Verification):**
  - Node.js `nanopack` CLI utility for bundling and signing mini-apps.
  - End-to-end integration test suite and unit tests with 100% test pass rate.
  - High-performance demo Mini-App (e.g., an Offline Coffee Ordering Micro-Frontend).

---

### Document Approval & Sign-Off
- **Architectural Review:** Approved for implementation following W3C MiniApp Standards, Google Modern Android Architecture, and Chromium Security guidelines.
