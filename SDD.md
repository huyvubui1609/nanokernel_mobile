# Solution Design Document (SDD)

## Project: NanoKernel Mobile
**High-Performance, Zero-Reflection Sandboxed Mini-App Container Runtime & Secure Native Bridge for Android Super-Apps**

---

### Document Control & Metadata
- **System Identifier:** `NANOKERNEL-SDD-V1`
- **Specification Version:** 1.0.0
- **Status:** DRAFT - PENDING ARCHITECTURAL APPROVAL
- **Author:** Principal Mobile Platform Architect (Super-App & Container Runtime Systems)
- **Target Platform:** Android SDK API 26 (Android 8.0 Oreo) through API 35+ (Android 15)
- **Companion Document:** [Business Requirements Document (BRD.md)](BRD.md)
- **License:** PolyForm Noncommercial License 1.0.0 (See [LICENSE](LICENSE))
- **Primary Codebase Modules:**
  - `:nanokernel-security` (Cryptographic verification, Ed25519 engine, Permission Broker)
  - `:nanokernel-bridge` (Zero-reflection JSON-RPC 2.0 router, Coroutine dispatchers, Event channels)
  - `:nanokernel-core` (Package unpacking, Virtual Origin asset loader, Lifecycle FSM, LRU memory pool)
  - `:app` (Sample Host Super-App showcase & integration tests)
  - `tooling/nanopack` (Node.js/TypeScript build, bundle, and Ed25519 signature tool)

---

## 1. Architectural Philosophy & System Invariants

NanoKernel Mobile is engineered to eliminate the fundamental trade-offs in modern mobile Super-App architectures: runtime binary bloat, dynamic execution security vulnerabilities, reflection-induced latency spikes, and unconstrained memory consumption.

```
┌────────────────────────────────────────────────────────────────────────────────────────┐
│                          NANOKERNEL CORE ARCHITECTURAL INVARIANTS                      │
├────────────────────────────────────────────────────────────────────────────────────────┤
│ 1. Zero-Reflection Guarantee: 100% compile-time, map-dispatched bridge routing.        │
│ 2. Same-Origin Policy (SOP) Isolation: Strict virtual origins (https://nanokernel... ) │
│ 3. Cryptographic Trust Gate: Atomic Ed25519 + SHA-256 verification before extraction.   │
│ 4. Bounded Heap & LRU Eviction: Hard cap on memory with auto-termination under pressure│
│ 5. Isolated POSIX Sandbox: Private filesystem extraction with 0700 permission masks.   │
│ 6. Asynchronous Non-Blocking Execution: UI thread 60 FPS guaranteed via Coroutines.   │
└────────────────────────────────────────────────────────────────────────────────────────┘
```

```mermaid
flowchart TD
    subgraph Tooling["Offline Tooling (nanopack CLI)"]
        WebSource["Web App Source\n(React, Vue, Svelte, HTML5)"]
        Packager["nanopack bundler"]
        Signer["Ed25519 Private Key Signer"]
        NAP["Mini-App Archive (.nap)\n[manifest + assets + signature]"]
        WebSource --> Packager --> Signer --> NAP
    end

    subgraph SecurityModule[":nanokernel-security"]
        TrustStore["Pre-configured Public Keys\n(Ed25519 / Android Keystore)"]
        Verifier["CryptoVerifier (Ed25519 + SHA-256)"]
        PermBroker["Dynamic Permission Broker\n(Manifest Gate + User Consent)"]
    end

    subgraph CoreModule[":nanokernel-core"]
        SafeUnpacker["Safe Unpacker (Zip Slip & POSIX 0700 Protected)"]
        AssetLoader["Virtual Origin Asset Loader\n(https://{label}.internal/)"]
        FSM["Lifecycle State Machine\n(Launch -> Show -> Hide -> Terminate)"]
        LRUPool["LRU Container Pool & Memory Watchdog"]
        WebViewSandbox["Hardened Chromium Sandbox\n(DOM Storage Scoped, File Access Prohibited)"]
    end

    subgraph BridgeModule[":nanokernel-bridge"]
        JSI["@JavascriptInterface Bridge Hook"]
        Router["Zero-Reflection Pre-compiled Action Router"]
        Dispatcher["Coroutine Dispatchers (Default / IO)"]
        EventStream["StateFlow Event Stream Broker"]
    end

    subgraph HostApp[":app (Super-App Host)"]
        HostUI["Host Navigation & Shell Viewport"]
        HostServices["Native Hardware (GPS, Camera, Storage, Biometrics)"]
    end

    NAP --> Verifier
    TrustStore --> Verifier
    Verifier -- Validated Digest --> SafeUnpacker
    SafeUnpacker --> AssetLoader --> WebViewSandbox
    WebViewSandbox <--> JSI <--> Router
    Router <--> PermBroker
    PermBroker <--> HostUI
    PermBroker -- Approved --> Dispatcher <--> HostServices
    FSM <--> LRUPool
    LRUPool -. Evict / Restore .-> WebViewSandbox
```

---

## 2. Multi-Module Project Structure & Dependency Graph

To prevent circular dependencies and guarantee separation of concerns, the project enforces a strict unidirectional dependency hierarchy:

```mermaid
graph TD
    App[":app (Host Super-App)"]
    Core[":nanokernel-core"]
    Bridge[":nanokernel-bridge"]
    Security[":nanokernel-security"]

    App --> Core
    App --> Bridge
    App --> Security
    Core --> Bridge
    Core --> Security
    Bridge --> Security
```

### Module Responsibilities & Build Artifacts

| Module | Namespace | Role & Scope | External Dependencies |
| :--- | :--- | :--- | :--- |
| `:nanokernel-security` | `io.nanokernel.security` | Cryptographic primitives (Ed25519 verification via BouncyCastle/Tink or native Java Security), Zip Slip mitigation, Android permissions mapping, user consent state store. | `androidx.security:security-crypto`, `kotlinx-coroutines-core` |
| `:nanokernel-bridge` | `io.nanokernel.bridge` | JSON-RPC 2.0 protocol (`org.json`), `addWebMessageListener` / `@JavascriptInterface` transport, zero-reflection pre-compiled handler map, async Coroutine dispatchers, core handlers. Ships the JS runtime at `src/main/assets/nanokernel_bridge.js` (+ `.d.ts`). | `:nanokernel-security` (`NanoResult`), `androidx.webkit:webkit`, `kotlinx-coroutines-core`, `kotlinx-coroutines-android` |
| `:nanokernel-core` | `io.nanokernel.core` | WebView hardening, `WebViewAssetLoader` / `shouldInterceptRequest` virtual origin handler, `.nap` package extraction, Mini-App lifecycle FSM, and LRU memory pool. | `:nanokernel-security`, `:nanokernel-bridge`, `androidx.webkit:webkit` |
| `:app` | `io.nanokernel.sample` | Host super-app shell, bottom-sheet permission UI, sample Mini-App showcase (Coffee Ordering App), end-to-end integration test harness. | `:nanokernel-core`, Jetpack Compose BOM, Material3 |
| `tooling/nanopack` | Node.js package | Developer CLI for bundling, manifest validation, SHA-256 digest creation, and Ed25519 signature generation. | `@noble/ed25519`, `archiver`, `commander` |

---

## 3. Subsystem 1: Container Architecture, Sandboxing & Package Lifecycle

### 3.1 Secure Virtual Origin & Same-Origin Policy (SOP) Enforcement

#### Why `file:///` and `content://` Schemes are Strictly Prohibited
1. **SOP Bypass Risk:** WebViews accessing `file:///` treat all local files as either sharing an origin or completely disabled for cross-file XMLHttpRequests/fetch. This allows an XSS attack in one Mini-App to read local database caches or files belonging to another Mini-App.
2. **Path Traversal & Data Theft:** An injected script running on `file:///android_asset/` or `file:///data/user/0/...` can probe internal storage files.
3. **Modern Web API Compatibility:** Secure web capabilities (WebCrypto, IndexedDB, ServiceWorkers, Fetch API) require a secure scheme (`https://`).

#### Virtual Origin Addressing Model
Each Mini-App is mapped to its own origin, a dedicated host under an internal domain managed entirely in-memory:
$$\text{Origin URL: } \texttt{https://\{label\}.internal/}$$

- Parent: the `.internal` TLD itself (non-routable; ICANN reserved it for private use). There is deliberately no shared parent label: Chromium treats an unknown TLD as a registry, so under a parent such as `nanokernel.internal` every app would share one site and a `Domain=nanokernel.internal` cookie would reach all of them. Directly under the TLD, each app is its own site.
- `label`: the first 32 lowercase hex chars of SHA-256(`appId`), computed only by `MiniAppOrigin.host(appId)` in `:nanokernel-bridge`. Hashing keeps every app a single DNS label: raw appIds may contain dots (which would nest hosts) and uppercase (which hosts fold away).
- Asset URI example: `https://{label}.internal/index.html` or `https://{label}.internal/assets/app.js`.
- Path separation under one shared host is **not** used: paths do not isolate origins, so `localStorage`, IndexedDB and cookies would be shared by every Mini-App.

#### Integration with `WebViewAssetLoader` & `shouldInterceptRequest`
NanoKernel leverages `androidx.webkit.WebViewAssetLoader` combined with a custom `PathHandler`. When network requests originate from the WebView:
1. Requests matching `https://{label}.internal/.*` are intercepted by `InternalAppPathHandler` (one `WebViewAssetLoader` per app: `createMiniAppAssetLoader(appId, assetsDir)`).
2. The path suffix is resolved relative to the verified private app storage:
   $$\text{Target File: } \texttt{context.filesDir/nanokernel/apps/\{appId\}/\{version\}/assets/\{path\}}$$
3. If the file exists within the directory boundaries, an input stream is opened and wrapped in a `WebResourceResponse` with correct MIME-types and strict HTTP security headers:
   - `Content-Security-Policy`: `default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: https:; connect-src 'self'; frame-ancestors 'none'`
   - `X-Content-Type-Options`: `nosniff`
   - `X-Frame-Options`: `DENY`
   - No `Access-Control-Allow-Origin`: every request is same-origin, and no other app may read these assets.
4. Any request that resolves outside the app's asset directory is rejected with `HTTP 403 Forbidden`. Requests for another app's host are not handled by this app's loader at all.
5. Any external network request (`http://` or `https://` outside the app's own origin) is governed by `NanoKernelWebViewClient`: main-frame navigation off the app origin is always refused (`shouldOverrideUrlLoading` and `shouldInterceptRequest`), and off-origin subresources load only over https from a host listed exactly in the manifest `allowedDomains`; everything else, including another app's origin, gets `403`. The page CSP (`connect-src 'self'`) still applies on top.

```mermaid
sequenceDiagram
    autonumber
    participant WV as Sandboxed WebView
    participant Client as NanoKernelWebViewClient
    participant Loader as WebViewAssetLoader
    participant Handler as InternalAppPathHandler
    participant Disk as Internal App Storage (POSIX 0700)

    WV->>Client: shouldInterceptRequest(url: "https://{label}.internal/main.js")
    Client->>Loader: shouldInterceptRequest(Uri)
    Loader->>Handler: handle(path: "main.js")
    Handler->>Handler: Validate canonical path within sandbox boundary
    alt Path Traversal Detected (e.g., /../)
        Handler-->>Client: WebResourceResponse(403, "Forbidden")
    else Valid Path
        Handler->>Disk: openInputStream(".../apps/coffee/1.0.0/assets/main.js")
        Disk-->>Handler: FileInputStream
        Handler-->>Loader: WebResourceResponse("application/javascript", "utf-8", stream, headers)
        Loader-->>Client: WebResourceResponse
        Client-->>WV: Render / Execute asset byte stream
    end
```

#### DOM Storage & Cookie Isolation
- WebSettings configured explicitly:
  ```kotlin
  settings.apply {
      javaScriptEnabled = true
      domStorageEnabled = true
      databaseEnabled = true
      allowFileAccess = false
      allowContentAccess = false
      allowFileAccessFromFileURLs = false
      allowUniversalAccessFromFileURLs = false
      mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
      cacheMode = WebSettings.LOAD_DEFAULT
  }
  ```
- Android WebView isolates IndexedDB, LocalStorage, Cache Storage and host-only cookies per origin. Because each Mini-App runs on its own `https://{label}.internal` origin, no Mini-App can read another's DOM storage or cookies, even inside one shared WebView data directory.
- Parent-domain cookie edge (fixed in v0.3.0): v0.2.0 used `https://{label}.nanokernel.internal`, and `CookieIsolationTest` (`:nanokernel-core` instrumented) showed on an API 37 emulator that a `Domain=nanokernel.internal` cookie set by one app reached every sibling. Hosts now sit directly under `.internal`; a `Domain=internal` cookie is rejected as a TLD cookie, and the same test passes.

---

### 3.2 Package Specification (`.nap`), Cryptographic Verification & Safe Unpacking

#### Structure of a `.nap` (Nano-App Package) Archive
A `.nap` archive is a standard zip container with a deterministic layout:
```
package.nap (Zip Archive)
├── manifest.json       # App configuration, permissions, entry point, semver
├── signature.sig       # 64-byte raw Ed25519 signature of manifest.json + digest
└── assets/             # Micro-frontend web bundle
    ├── index.html      # Main viewport entry point
    ├── app.js          # Application script bundle
    ├── app.css         # Stylesheet bundle
    └── icon.png        # Mini-App launcher icon
```

#### Manifest Structure (`manifest.json`)
```json
{
  "appId": "com.nanokernel.coffeeshop",
  "version": "1.0.4",
  "versionCode": 104,
  "name": "Coffee Express",
  "entry": "index.html",
  "minKernelVersion": "1.0.0",
  "permissions": [
    "scope.location",
    "scope.storage.secure",
    "scope.biometrics"
  ],
  "network": {
    "allowedDomains": ["api.coffee-express.com"]
  },
  "assetDigest": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
}
```

#### Ed25519 Verification & Tamper-Proof Extraction Sequence
The cryptographic verification must occur **in-memory** or in a temporary staging cache before any target execution directory is touched:

```mermaid
flowchart TD
    Start([Download / Receive .nap Archive]) --> StageTemp[Stage to in-memory byte buffer or temp file]
    StageTemp --> ReadZip[Open ZipInputStream]
    ReadZip --> ExtractSig[Read signature.sig & manifest.json]
    ExtractSig --> HashCalc[Compute SHA-256 over manifest.json bytes]
    HashCalc --> VerifySig{Verify Ed25519 Signature\nagainst Master Public Key}
    
    VerifySig -- INVALID --> AbortTampered[Abort: SecurityException - TamperedPackage]
    VerifySig -- VALID --> VerifyAssetsDigest[Compute Cumulative SHA-256 of all assets/]
    
    VerifyAssetsDigest --> MatchDigest{Matches manifest\nassetDigest?}
    MatchDigest -- NO --> AbortCorrupt[Abort: SecurityException - AssetMismatch]
    MatchDigest -- YES --> PrepareTarget[Resolve Destination Directory:\ncontext.filesDir/nanokernel/apps/{appId}/{version}/]
    
    PrepareTarget --> ZipSlipCheck{Verify Canonical Path:\npath.startsWith(targetDir)}
    ZipSlipCheck -- ESCAPES (Zip Slip) --> AbortSecurity[Abort: SecurityException - ZipSlipAttack]
    ZipSlipCheck -- SAFE --> WriteDisk[Write assets to private storage with POSIX 0700]
    WriteDisk --> CommitReady[Mark Version Active in Local Package Registry]
    CommitReady --> Complete([Ready for Execution])
```

#### `assetDigest` Algorithm (shared contract with `nanopack sign`)
For every file under `assets/` (path relative to `assets/`, `/` separators), build one line `"<sha256hex(content)>  <path>\n"` (two spaces). Sort lines by path using UTF-16 code-unit order (Kotlin `String.compareTo` / JS default `sort()`), concatenate, and take lowercase SHA-256 hex of the UTF-8 bytes. `signature.sig` is the raw 64-byte Ed25519 signature over `SHA-256(manifest.json bytes)`, so the signature covers the assets transitively. Archives may contain only `manifest.json`, `signature.sig` and `assets/**`.
#### Zip Slip Vulnerability Mitigation
Zip archives can contain malicious paths like `../../../../system/etc/malicious.sh`. Every extraction entry must pass canonical directory validation:
```kotlin
val targetDirectory = File(context.filesDir, "nanokernel/apps/$appId/$version")
val entryFile = File(targetDirectory, zipEntry.name)
val canonicalDestPath = entryFile.canonicalPath
if (!canonicalDestPath.startsWith(targetDirectory.canonicalPath + File.separator)) {
    throw SecurityException("Zip Slip path traversal attempt detected: ${zipEntry.name}")
}
```

#### POSIX `0700` File Permissions
Extracted directories and files are written inside `context.filesDir`, which by default on Android is isolated via Linux kernel UID sandbox. NanoKernel explicitly sets POSIX permissions via `File.setReadable(true, true)` and `File.setExecutable(true, true)` (accessible only by the owner application UID).

---

## 4. Subsystem 2: High-Throughput, Zero-Reflection Native Bridge Engine

### 4.1 JSON-RPC 2.0 Bidirectional Framing

NanoKernel replaces arbitrary JavaScript string evaluation with deterministic JSON-RPC 2.0 framing.

#### Protocol Framing Specifications

**1. Mini-App $\to$ Native Invocation (Request):**
```json
{
  "jsonrpc": "2.0",
  "id": "req-98213",
  "action": "Device.getBatteryStatus",
  "params": {}
}
```

**2. Native $\to$ Mini-App Return (Success Response):**
```json
{
  "jsonrpc": "2.0",
  "id": "req-98213",
  "result": {
    "level": 88,
    "isCharging": true,
    "thermalState": "NORMAL"
  },
  "error": null
}
```

**3. Native $\to$ Mini-App Return (Error Response):**
```json
{
  "jsonrpc": "2.0",
  "id": "req-98213",
  "result": null,
  "error": {
    "code": -32002,
    "message": "User consent denied: scope.location"
  }
}
```

**4. Native $\to$ Mini-App Asynchronous Event Push:**
```json
{
  "jsonrpc": "2.0",
  "event": "Network.statusChanged",
  "data": {
    "isConnected": true,
    "type": "WIFI"
  },
  "subscriptionId": "sub-1004"
}
```

**Framing rules (as shipped in Phase 2):**
- The method field is `action`, not standard JSON-RPC `method`. `id` must be a non-blank string; `params` is optional but must be an object when present.
- Payloads over 1 MB (UTF-16 chars) are rejected with `-32600` before parsing.
- A request with unparseable JSON gets `"id": null`. Any other rejection echoes the request `id` when it is readable.
- `-32603` always carries the fixed message `"Internal error"`. Exception text and stack traces never reach JS.
- Identity (`appId`) comes from the native `BridgeContext` bound with the WebView, never from the payload.

#### Standard Error Codes Table

| Code | Meaning | Context / Rationale |
| :--- | :--- | :--- |
| `-32700` | Parse Error | Invalid JSON string received by native bridge. |
| `-32600` | Invalid Request | JSON payload did not conform to JSON-RPC 2.0 format. |
| `-32601` | Method Not Found | Action is not registered in the Pre-compiled Action Router. |
| `-32602` | Invalid Params | Input parameters failed validation or type casting. |
| `-32603` | Internal Error | Unhandled Kotlin runtime exception occurred. |
| `-32001` | Unauthorized Action | Manifest did not declare the permission scope for this action. |
| `-32002` | User Consent Denied | User explicitly rejected the permission prompt. |
| `-32003` | Target Unavailable | Hardware sensor or requested service is unsupported or disabled. |

---

### 4.2 TypeScript / Web-Side Bridge Specification

The Mini-App runtime expects a global `window.NanoKernel` object injected at `document_start` before any page scripts execute.

```typescript
/**
 * Global NanoKernel Client SDK Interface
 */
export interface JsonRpcRequest {
  jsonrpc: '2.0';
  id: string;
  action: string;
  params?: Record<string, any>;
}

/** Exactly one of `result` / `error` is non-null. `id` is null only for unparseable requests. */
export interface JsonRpcResponse<T = any> {
  jsonrpc: '2.0';
  id: string | null;
  result: T | null;
  error: {
    code: number;
    message: string;
    data?: any;
  } | null;
}

export interface NanoKernelBridge {
  /**
   * Invokes a native action asynchronously and returns a Promise.
   */
  invoke<T = any>(action: string, params?: Record<string, any>): Promise<T>;

  /**
   * Subscribes to a continuous native event stream.
   * Returns an unsubscribe function.
   */
  on<T = any>(event: string, callback: (data: T) => void): () => void;
}

declare global {
  interface Window {
    NanoKernel: NanoKernelBridge;
    __nanokernel_native_dispatch?: {
      postMessage(payloadJson: string): void;
    };
    __nanokernel_js_callback(responseJson: string): void;
    __nanokernel_js_event(eventJson: string): void;
  }
}
```

#### Internal Bridge Injection Script (`nanokernel_bridge.js`)

The single source of truth is [`nanokernel-bridge/src/main/assets/nanokernel_bridge.js`](nanokernel-bridge/src/main/assets/nanokernel_bridge.js), with types in `nanokernel_bridge.d.ts` next to it. `nanopack` (Phase 4) references this file instead of keeping a copy. It is not duplicated here. Behaviour:

- Injected with `WebViewCompat.addDocumentStartJavaScript` for the app's own origin only (`MiniAppOrigin.of(appId)`) when `DOCUMENT_START_SCRIPT` is supported. Otherwise `:nanokernel-core` serves it at `/__nanokernel/bridge.js` on the app origin (`createMiniAppAssetLoader(..., bridgeScript)`) and the page loads it with a normal `<script>` tag, which `script-src 'self'` allows. Double loading is a no-op.
- Request ids come from `crypto.randomUUID()` (counter plus random as a fallback).
- Each request times out after 30 s, rejecting with `{ code: -32603 }` and removing its pending entry.
- Primary transport replies arrive through `__nanokernel_native_dispatch.onmessage`; fallback replies arrive through `evaluateJavascript("window.__nanokernel_js_callback(<JSON string literal>)")`. Push events arrive through `window.__nanokernel_js_event`.
- `window.NanoKernel`, `__nanokernel_js_callback` and `__nanokernel_js_event` are defined non-writable and non-configurable, and `NanoKernel` is frozen.
- A throwing event listener is logged and does not stop the other listeners.
- Promises reject with the JSON-RPC `error` object (`{ code, message }`), never an `Error` from native.

---

### 4.3 Zero-Reflection Action Router Architecture

#### Elimination of Reflection & Next-Gen Bridge Transports
Standard Android bridges often invoke Kotlin methods dynamically using `Method.invoke()` or Kotlin KCallable reflection. This has fatal flaws:
- **Invocation Overhead:** Reflection on Android ART requires method verification, unboxing, and boxing, adding 5ms to 25ms of latency.
- **R8 / ProGuard Breakage:** Obfuscation strips or renames method signatures, leading to runtime `NoSuchMethodException`.
- **Zero Type Safety:** Parameter parsing failures produce unhandled exceptions during execution.

#### Dual-Transport Strategy (AndroidX WebKit `addWebMessageListener` & `@JavascriptInterface`)
To adhere to official Google AndroidX WebKit best practices (up to Android 15/16):
1. **Primary Transport (`WebViewCompat.addWebMessageListener`):**
   - When `WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)` is true, the engine uses `addWebMessageListener` bound strictly to `setOf(MiniAppOrigin.of(context.appId))`, the bound app's own origin.
   - **Hardware-Enforced Origin Check:** Chromium verifies at the C++ IPC layer that the calling frame's origin matches the bound app's origin before dispatching to Kotlin. This provides zero-trust defense-in-depth against malicious frames or XSS injection.
   - The listener also drops messages where `isMainFrame == false` or `sourceOrigin` is not exactly that origin, and replies through the `JavaScriptReplyProxy`.
   - **Identity cannot follow navigation:** if the WebView navigates to another Mini-App's origin, neither the listener object nor the bridge script exists there, and any message is dropped. A page can only ever speak as the app whose origin it runs on.
2. **Fallback Transport (`@JavascriptInterface`):**
   - Used only when `WEB_MESSAGE_LISTENER` is unsupported. Replies go through `evaluateJavascript` with the JSON passed as a `JSONObject.quote` string literal (U+2028/U+2029 escaped), and only when the WebView URL is on the bound app's origin.
   - Known limit: `@JavascriptInterface` cannot see the calling frame, so any frame in the WebView can invoke actions.
3. **Threading:** the listener / JavaBridge thread only hands the raw string to a `CoroutineScope` owned by the binding. Parsing and handlers run on the injected compute dispatcher (handlers switch to IO for disk). Replies post on main. `BridgeBinding.unbind()` cancels the scope.

#### Pre-compiled Map Architecture & Execution Flow
NanoKernel stores bridge handlers in an immutable, pre-registered map:
$$\texttt{val registry = ConcurrentHashMap<String, BridgeActionHandler>()}$$

```mermaid
sequenceDiagram
    autonumber
    participant JS as WebView JavaScript Thread
    participant JSI as @JavascriptInterface (JavaBridge Thread)
    participant Router as Pre-compiled ActionRouter
    participant Handler as Concrete Action Handler
    participant Dispatcher as Dispatchers.Default / IO
    participant UI as Dispatchers.Main (UI Thread)

    JS->>JSI: postMessage(payloadJson)
    Note over JSI: Zero work on JavaBridge thread.<br/>Fast unmarshalling only.
    JSI->>Router: route(payloadJson)
    Router->>Router: Fast O(1) Map Lookup by action key
    Router->>Dispatcher: launch(Dispatchers.Default)
    Dispatcher->>Handler: execute(request.params, context)
    Handler-->>Dispatcher: NanoResult.Success(data)
    Dispatcher->>UI: evaluateJavascript("__nanokernel_js_callback(...)")
    UI-->>JS: Promise.resolve(result)
```

#### Latency Budget Target ($< 5\text{ms}$)
- **Step 1 (JSI Thread Transfer):** $< 0.4\text{ms}$
- **Step 2 (JSON Parsing & Map Lookup):** $< 0.6\text{ms}$
- **Step 3 (Coroutine Offload & Execution):** $< 2.5\text{ms}$ (for local hardware queries)
- **Step 4 (evaluateJavascript Return):** $< 1.0\text{ms}$
- **Total Round-Trip Budget:** $\le 4.5\text{ms}$

---

## 5. Subsystem 3: Permission Broker & Lifecycle State Machine

### 5.1 Dynamic Permission Broker

Privileged APIs (Camera, Location, Secure Storage, Biometrics) are isolated behind a 3-stage Policy Gate (`PermissionBroker`, `:nanokernel-security`). The bridge adapter `brokerPermissionGate(broker, CORE_ACTION_SCOPES)` runs it before the handler; actions missing from the action-to-scope map need no scope. The scope catalogue is closed: `scope.camera`, `scope.location`, `scope.biometrics`, `scope.storage.secure`, and `MiniAppManifest` rejects any other scope at install time.

```mermaid
flowchart TD
    InvokeReq["Bridge Action: SecureStorage.getItem"] --> CheckManifest{"1. Manifest Declaration Check\nIs 'scope.storage.secure' in the verified manifest?"}
    
    CheckManifest -- No --> RejectManifest["PermissionError.NotDeclared\n-> -32001"]
    CheckManifest -- Yes --> CheckCache{"2. Consent Store Check\nCached decision for (appId, scope)?"}
    
    CheckCache -- GRANTED --> CheckOS{"3. Scope needs an OS permission?\ncheckSelfPermission() == GRANTED?"}
    CheckCache -- DENIED --> RejectDenied["PermissionError.ConsentDenied\n-> -32002"]
    CheckCache -- None --> ShowConsentSheet["ConsentPrompter (host bottom sheet)\none prompt per (appId, scope) via Mutex"]
    
    ShowConsentSheet --> UserChoice{User Decision}
    UserChoice -- Allow --> SaveGrant["Store GRANTED in nanokernel_consent"] --> CheckOS
    UserChoice -- Deny --> SaveDeny["Store DENIED in nanokernel_consent"] --> RejectDenied
    UserChoice -- Dismiss --> RejectDenied
    
    CheckOS -- "No OS permission (null) / Yes" --> ExecuteNative["Run handler"]
    CheckOS -- No --> RequestOS["OsPermissionRequester (host Activity)"]
    RequestOS --> OSResult{OS Result}
    OSResult -- Approved --> ExecuteNative
    OSResult -- Rejected --> RejectOS["PermissionError.OsPermissionDenied\n-> -32003"]
```

- Declared scopes come from a `(appId) -> Set<String>` lookup that `MiniAppEngine` fills from the verified manifest at launch; they are never read from JS.
- Scope to OS permission: `scope.camera` → `CAMERA`, `scope.location` → `ACCESS_FINE_LOCATION`, `scope.biometrics` and `scope.storage.secure` → none (`USE_BIOMETRIC` is install-time).
- The consent store is the private `SharedPreferences` file `nanokernel_consent`. Consent is not secret, so it is not encrypted; a rooted device can edit it. A dismissed sheet denies only that request and is not cached. `revokePermission` / `clearCache(appId)` delete entries.
- `PermissionError` maps to `BridgeError` in exactly one place (`PermissionError.toBridgeError()` in `:nanokernel-bridge`).
- Known limit: the `@JavascriptInterface` fallback transport cannot see the calling frame, so on old WebViews any frame in the app's WebView can call privileged actions. The broker still checks the bound `appId`; frame-level isolation only exists on the `WebMessageListener` transport.

Shipped privileged action family: `SecureStorage.getItem` / `setItem` / `removeItem` (`scope.storage.secure`). Values are AES-256-GCM encrypted with a non-exportable Android Keystore key per app (alias `nanokernel_secure_{appId}`), the storage key is bound as AAD, and ciphertexts live in `nanokernel_secure_{appId}`. Key and value limits match `Storage.*`. Camera, location and biometrics handlers come later.

---

### 5.2 Mini-App Lifecycle State Machine

The container coordinates lifecycle transitions synchronized with the host Activity/Fragment and system events.

```mermaid
stateDiagram-v2
    [*] --> UNINITIALIZED
    
    UNINITIALIZED --> LAUNCHING : launchMiniApp(appId)
    LAUNCHING --> VISIBLE : onPageFinished & Bridge Injected\n[DOM: onAppLaunch -> onAppShow]
    
    VISIBLE --> BACKGROUND : Host Activity onPause / User switches tab\n[DOM: onAppHide]
    BACKGROUND --> VISIBLE : User returns to Mini-App\n[DOM: onAppShow]
    
    BACKGROUND --> TERMINATING : LRU Memory Eviction / Low RAM Event\n[DOM: onAppTerminate]
    VISIBLE --> TERMINATING : User closes Mini-App\n[DOM: onAppTerminate]
    LAUNCHING --> TERMINATING : Closed or host destroyed before the entry page finished\n[DOM: onAppTerminate]
    
    TERMINATING --> DESTROYED : WebView Detached & Heap Reclaimed
    DESTROYED --> [*]
```

Shipped as the pure function `transition(state, event): NanoResult<MiniAppState, EngineError>` (`io.nanokernel.core.lifecycle`). Any pair not drawn above returns `EngineError.IllegalTransition` and never throws. `Launching → Terminating` was added so a container closed mid-load is still destroyed instead of leaking its WebView. `MiniAppLifecycleObserver(container, scope)` maps host `onResume` → `show()`, `onPause` → `hide()` and `onDestroy` → `terminate()`; calls that are illegal in the current state are ignored.

#### Lifecycle Event Dispatch Mapping

| Container Event | Trigger Condition | DOM Event Name | Web Action / State |
| :--- | :--- | :--- | :--- |
| `LAUNCH` | First load, package extracted & ready. | `onAppLaunch` | Mount UI tree, restore saved state. |
| `SHOW` | Mini-App becomes visible in viewport. | `onAppShow` | Resume animations, reconnect WebSockets. |
| `HIDE` | Host app paused or tab switched. | `onAppHide` | Pause audio/video, pause timers. |
| `TERMINATE` | User explicitly closes or LRU evicted. | `onAppTerminate` | Commit state to local storage synchronously. |

DOM events reuse the bridge event path, `router.emitEvent(name, data, targetAppId = appId)`, so each event reaches only its own app. On terminate the container emits `onAppTerminate`, keeps the bridge bound for a fixed 200 ms grace (so `Storage.*` calls from the handler can finish), then unbinds, stops loading, detaches and calls `WebView.destroy()`. WebView state is never snapshotted; a Mini-App persists its own state.

---

### 5.3 LRU Memory Watchdog & Eviction Policy

To keep memory overhead bounded under the strict **$< 18\text{ MB}$ per Mini-App baseline**, the engine maintains a bounded Least-Recently-Used (`LruContainerPool`):

```kotlin
class LruContainerPool(
    private val maxConcurrentInstances: Int = 3
)
```

#### Memory Pressure Eviction Workflow
The engine registers itself as a `ComponentCallbacks2` on the application context and unregisters in `shutdown()`. Android 14+ only delivers `TRIM_MEMORY_UI_HIDDEN` and `TRIM_MEMORY_BACKGROUND`, so the policy keys on those:

```mermaid
flowchart TD
    MemorySignal["Android OS: onTrimMemory(level) / onLowMemory()"] --> CheckLevel{Memory Level}
    
    CheckLevel -- "level >= TRIM_MEMORY_BACKGROUND\nor TRIM_MEMORY_RUNNING_CRITICAL (API < 34)\nor onLowMemory" --> IterateLRU["Every BACKGROUND container, LRU first"]
    CheckLevel -- "TRIM_MEMORY_UI_HIDDEN / anything else" --> NoOp["No eviction"]
    
    IterateLRU --> EvictInstance["1. Remove from pool\n2. terminate(): onAppTerminate, grace, unbind\n3. webView.destroy()"]
```

- `LruContainerPool` is a `LinkedHashMap(accessOrder = true)` touched only on main. `get(appId)` (used by `launchMiniApp`) marks a container most recently used.
- Launching a new app when the pool is full terminates the least recently used `Background` container first. If none is `Background` (e.g. all `Visible`), `admit` returns `EngineError.PoolFull` and creates nothing; `Visible` containers are never evicted.
- One viewport: `launchMiniApp` hides any other `Visible` container before showing or creating the target.
- The 18 MB per-app heap baseline depends on the Chromium renderer, which is shared by all WebViews in one process. It has not been measured on a device.

---

## 6. Subsystem 4: Data Contracts & Public Interfaces

The following contracts represent the authoritative source code specification for the engine. All implementation code must strictly implement these interfaces.

### 6.1 Core Result Monad & Error Model (`:nanokernel-security` / `:nanokernel-bridge`)

Shipped in Phase 1/2. There is no `io.nanokernel.common` module: `:nanokernel-bridge` depends on `:nanokernel-security` and reuses its `NanoResult`. Each module owns its own error type instead of one `NanoError` root.

```kotlin
package io.nanokernel.security.model

sealed class NanoResult<out T, out E> {
    data class Success<out T>(val data: T) : NanoResult<T, Nothing>()
    data class Error<out E>(val error: E) : NanoResult<Nothing, E>()
}

sealed class SecurityError {
    data object InvalidSignature : SecurityError()
    data object MalformedPublicKey : SecurityError()
    data object DigestMismatch : SecurityError()
    data class ExecutionError(val message: String, val cause: Throwable? = null) : SecurityError()
}
```

```kotlin
package io.nanokernel.bridge.protocol

/** Bridge failures, each carrying its JSON-RPC code (§4.1). `message` is sent to JS verbatim. */
sealed class BridgeError(val code: Int, val message: String) {
    data object ParseError : BridgeError(-32700, "Parse error")
    data class InvalidRequest(val reason: String) : BridgeError(-32600, "Invalid request: $reason")
    data class ActionNotFound(val action: String) : BridgeError(-32601, "Action not found: $action")
    data class InvalidParams(val reason: String) : BridgeError(-32602, "Invalid params: $reason")
    data object InternalError : BridgeError(-32603, "Internal error")   // never carries exception text
    data class UnauthorizedAction(val scope: String) : BridgeError(-32001, "Scope not declared: $scope")
    data class ConsentDenied(val scope: String) : BridgeError(-32002, "User consent denied: $scope")
    data class TargetUnavailable(val target: String) : BridgeError(-32003, "Target unavailable: $target")
}
```

---

### 6.2 Cryptography, Package Verification & Permission Broker (`:nanokernel-security`)

```kotlin
package io.nanokernel.security.crypto

interface CryptoVerifier {
    /** Ed25519 over the SHA-256 digest of manifest.json. `Success(false)` means a well-formed but wrong signature. */
    fun verifyEd25519(contentDigest: ByteArray, signature: ByteArray, publicKey: ByteArray): NanoResult<Boolean, SecurityError>
    fun computeSha256(data: ByteArray): ByteArray
}
```

```kotlin
package io.nanokernel.security.permission

object PermissionScopes {
    const val CAMERA = "scope.camera"; const val LOCATION = "scope.location"
    const val BIOMETRICS = "scope.biometrics"; const val SECURE_STORAGE = "scope.storage.secure"
    val osPermissions: Map<String, String?>   // scope -> Android runtime permission, null = none
    val all: Set<String>
}

sealed class PermissionError {
    abstract val scope: String
    data class NotDeclared(override val scope: String) : PermissionError()        // -> -32001
    data class ConsentDenied(override val scope: String) : PermissionError()      // -> -32002
    data class OsPermissionDenied(override val scope: String) : PermissionError() // -> -32003
}

data class ConsentRequest(val appId: String, val scope: String, val reason: String?)
enum class ConsentDecision { ALLOW, DENY, DISMISS }   // DISMISS denies this request only, never cached

fun interface ConsentPrompter { suspend fun prompt(request: ConsentRequest): ConsentDecision }
fun interface OsPermissionRequester { suspend fun request(permission: String): Boolean }

class PermissionBroker(
    context: Context,
    declaredScopes: (appId: String) -> Set<String>,   // from the verified manifest, supplied by core
    prompter: ConsentPrompter,
    osRequester: OsPermissionRequester,
    io: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun checkOrRequestPermission(appId: String, scope: String, promptReason: String? = null): NanoResult<Unit, PermissionError>
    suspend fun revokePermission(appId: String, scope: String)
    suspend fun clearCache(appId: String)
}
```

The host app supplies `ConsentPrompter` (the sample's `ComposeConsentPrompter` + `ConsentBottomSheet` in `:app`) and `OsPermissionRequester`. The broker has no Android UI.

---

### 6.3 Zero-Reflection Bridge Contracts (`:nanokernel-bridge`)

```kotlin
package io.nanokernel.bridge

import io.nanokernel.bridge.protocol.BridgeError
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.SharedFlow
import org.json.JSONObject

/** Built by the host when it binds a WebView. Identity is never read from the JS payload. */
data class BridgeContext(val appId: String, val containerId: String)

fun interface BridgeActionHandler {
    suspend fun handle(params: JSONObject, context: BridgeContext): NanoResult<JSONObject, BridgeError>
}

/** `targetAppId == null` is a broadcast; use it only for host-wide signals, never app-private data. */
data class BridgeEvent(val event: String, val data: JSONObject, val targetAppId: String?) {
    fun isFor(appId: String): Boolean
}

interface BridgeRouter {
    /** Throws IllegalArgumentException on a duplicate action name. */
    fun registerHandler(action: String, handler: BridgeActionHandler): BridgeRouter
    /** Parses, routes and serializes on the injected compute dispatcher. Unknown action -> -32601, exception -> -32603. */
    suspend fun dispatch(requestJson: String, context: BridgeContext): String
    val eventFlow: SharedFlow<BridgeEvent>
    suspend fun emitEvent(event: String, data: JSONObject, targetAppId: String? = null)
}

data class BridgeDispatchers(val compute: CoroutineDispatcher, val io: CoroutineDispatcher, val main: CoroutineDispatcher)

/** Runs before every handler. Production wiring is brokerPermissionGate(broker, CORE_ACTION_SCOPES); no allow-all default. */
fun interface PermissionGate {
    suspend fun check(action: String, context: BridgeContext): BridgeError?
}
```

Shipped implementations:

| Type | Package | Notes |
| :--- | :--- | :--- |
| `JsonRpcRequest` / `JsonRpcResponse` / `JsonRpcError` / `JsonRpcCodec` | `io.nanokernel.bridge.protocol` | `org.json` only; payloads over 1 MB are rejected with `-32600` before parsing. Responses always carry `jsonrpc`, `id`, `result`, `error`, exactly one of the last two non-null. |
| `ActionRouter(dispatchers, permissionGate)` | `io.nanokernel.bridge.router` | `ConcurrentHashMap<String, BridgeActionHandler>`. The gate is required. |
| `brokerPermissionGate(broker, actionScopes)` | `io.nanokernel.bridge.router` | Adapts `PermissionBroker` to `PermissionGate`; the only `PermissionError` → `BridgeError` mapping. |
| `BridgeTransport.bind(webView, router, context, bridgeScript)` → `BridgeBinding` | `io.nanokernel.bridge.transport` | `addWebMessageListener` (main frame + exact origin only), `@JavascriptInterface` fallback, `addDocumentStartJavaScript`. `unbind()` cancels the scope and removes the listener and script. |
| `MiniAppOrigin.of(appId)` / `host(appId)` | `io.nanokernel.bridge.transport` | Single place that derives an app's origin; used by the bridge (allowed origin) and by `:nanokernel-core` (asset loader domain). |
| `BridgeScript.load(context)` | `io.nanokernel.bridge.transport` | Reads `nanokernel_bridge.js` from the bridge AAR assets. |
| `registerCoreHandlers(router, appContext, navigationHost, dispatchers, secureKeys)` | `io.nanokernel.bridge.handler` | Registers `Device.*`, `Storage.*`, `SecureStorage.*`, `Navigation.*` by string literal. `NavigationHost` is a host-supplied `fun interface`; `secureKeys` defaults to `AndroidKeystoreKeys`. |
| `CORE_ACTION_SCOPES` | `io.nanokernel.bridge.handler` | The explicit action → scope map (`SecureStorage.*` → `scope.storage.secure`). |

---

### 6.4 Container Engine & Lifecycle Contracts (`:nanokernel-core`)

```kotlin
package io.nanokernel.core.lifecycle

sealed interface MiniAppState {
    data object Uninitialized : MiniAppState
    data object Launching : MiniAppState
    data object Visible : MiniAppState
    data object Background : MiniAppState
    data object Terminating : MiniAppState
    data object Destroyed : MiniAppState
}

enum class LifecycleEvent { LAUNCH, PAGE_FINISHED, SHOW, HIDE, TERMINATE, RELEASED }

/** §5.2 table; illegal pairs return EngineError.IllegalTransition and never throw. */
fun transition(state: MiniAppState, event: LifecycleEvent): NanoResult<MiniAppState, EngineError>

class MiniAppLifecycleObserver(container: MiniAppContainer, scope: CoroutineScope) : DefaultLifecycleObserver
```

```kotlin
package io.nanokernel.core

/** Install failures wrap PackageInstallError (io.nanokernel.core.pack) instead of duplicating its cases. */
sealed class EngineError {
    data class Install(val cause: PackageInstallError) : EngineError()
    data class NotInstalled(val appId: String) : EngineError()
    data class NotRunning(val appId: String) : EngineError()
    data class PoolFull(val maxConcurrentInstances: Int) : EngineError()
    data class IllegalTransition(val from: MiniAppState, val event: LifecycleEvent) : EngineError()
}

interface MiniAppContainer {
    val appId: String
    val containerId: String
    val currentState: MiniAppState
    val containerView: View

    suspend fun show(): NanoResult<Unit, EngineError>       // Background -> Visible, DOM onAppShow
    suspend fun hide(): NanoResult<Unit, EngineError>       // Visible -> Background, DOM onAppHide
    suspend fun terminate(): NanoResult<Unit, EngineError>  // -> Terminating -> Destroyed, DOM onAppTerminate
}

/** Hardened WebView (hardenWebView + NanoKernelWebViewClient) + BridgeBinding. Construction loads the entry page (Launching). */
class WebViewMiniAppContainer(
    context: Context, installed: InstalledPackage, router: BridgeRouter, bridgeScript: String,
    dispatchers: BridgeDispatchers = BridgeDispatchers.Default, terminateGraceMs: Long = 200
) : MiniAppContainer

class MiniAppEngine(
    context: Context,
    consentPrompter: ConsentPrompter,
    osPermissionRequester: OsPermissionRequester,
    navigationHost: NavigationHost,
    maxConcurrentInstances: Int = 3,
    dispatchers: BridgeDispatchers = BridgeDispatchers.Default
) : ComponentCallbacks2 {
    val permissionBroker: PermissionBroker
    suspend fun installPackage(packageFile: File, trustedPublicKey: ByteArray): NanoResult<MiniAppManifest, EngineError>
    /** Pooled container (shown if Background) or a new one from the highest installed versionCode. */
    suspend fun launchMiniApp(appId: String): NanoResult<MiniAppContainer, EngineError>
    suspend fun terminateMiniApp(appId: String): NanoResult<Unit, EngineError>
    override fun onTrimMemory(level: Int)
    suspend fun shutdown()   // unregisters ComponentCallbacks2, destroys every container
}
```

Shipped implementations:

| Type | Package | Notes |
| :--- | :--- | :--- |
| `MiniAppManifest.parse` | `io.nanokernel.core.pack` | Rejects unknown scopes (outside `PermissionScopes.all`) as `ManifestInvalid`. |
| `hardenWebView(webView)` | `io.nanokernel.core.view` | Applies the §3.1 WebSettings. |
| `NanoKernelWebViewClient(appId, assetLoader, allowedDomains, pageFinished)` | `io.nanokernel.core.view` | Own origin is served only by the asset loader (404 otherwise, never the network). Off-origin main-frame navigation is always refused. Off-origin subresources load only over https from an exact `allowedDomains` host; everything else gets 403. |
| `LruContainerPool(maxConcurrentInstances = 3)` | `io.nanokernel.core.pool` | `LinkedHashMap(accessOrder = true)`, main thread only. See §5.3. |

---

## 7. Developer Tooling Specification (`tooling/nanopack`)

The `nanopack` utility is a cross-platform CLI designed to run on development workstations (Node.js 18+).

### 7.1 CLI Commands & Workflow

1. **`nanopack init <app-name>`**
   - Scaffolds a starter Mini-App project with standard `manifest.json`, Tailwind CSS, and TypeScript runtime hooks.
2. **`nanopack build`**
   - Invokes frontend bundler (Vite / Rollup) to output static production assets into `./dist`.
3. **`nanopack sign --key <ed25519-private-key.pem>`**
   - Computes SHA-256 digest of all assets in `./dist`.
   - Injects `assetDigest` into `manifest.json`.
   - Signs `manifest.json` using Ed25519 to generate `signature.sig`.
4. **`nanopack pack --output <filename.nap>`**
   - Compresses `manifest.json`, `signature.sig`, and `assets/` into a release `.nap` bundle.

```
nanopack build & pack sequence:
  ./src (React/Vue/JS) ──(vite build)──> ./dist ──(sha256 digest)──> manifest.json
                                                                           │
                                                                 (Ed25519 Sign)
                                                                           │
                                                                           ▼
  package.nap <──(zip)── [manifest.json + signature.sig + assets/ (dist)]
```

---

## 8. Work Breakdown Structure (WBS) & Implementation Roadmap

The development of NanoKernel Mobile is organized into 4 sequential execution phases:

```mermaid
gantt
    title NanoKernel Mobile Implementation Roadmap
    dateFormat  YYYY-MM-DD
    section Phase 1: Security & Packaging
    Crypto Engine & Ed25519 Verifier        :p1_1, 2026-12-22, 3d
    Safe Zip Unpacker & ZipSlip Guard        :p1_2, after p1_1, 2d
    Virtual Origin AssetLoader               :p1_3, after p1_2, 3d
    section Phase 2: Native Bridge
    JSON-RPC 2.0 Framing & TypeScript SDK   :p2_1, after p1_3, 2d
    Zero-Reflection Pre-compiled Router     :p2_2, after p2_1, 3d
    Core Handlers (Device, Storage, Nav)    :p2_3, after p2_2, 3d
    section Phase 3: Runtime & Lifecycle
    Permission Broker & BottomSheet UI      :p3_1, after p2_3, 3d
    Lifecycle FSM (Launch/Show/Hide/Term)   :p3_2, after p3_1, 2d
    LRU Memory Watchdog & onTrimMemory      :p3_3, after p3_2, 2d
    section Phase 4: App, Tooling & Verification
    nanopack Node.js Bundler CLI            :p4_1, after p3_3, 3d
    Sample Mini-App (Coffee Ordering)       :p4_2, after p4_1, 2d
    Host Super-App & Integration Tests      :p4_3, after p4_2, 3d
```

### Phase 1: Security Primitives, Cryptographic Verification & Asset Loading Pipeline
- [x] **1.1 Gradle Infrastructure & Dependencies Setup:**
  - [x] Configure `gradle/libs.versions.toml` with AndroidX WebKit, AndroidX Security Crypto, BouncyCastle/Ed25519 dependencies.
  - [x] Scaffold `build.gradle.kts` for `:nanokernel-security`, `:nanokernel-bridge`, `:nanokernel-core`, and `:app`.
- [x] **1.2 Cryptographic Verification Engine (`:nanokernel-security`):**
  - [x] Implement `CryptoVerifier` supporting Ed25519 signature validation over SHA-256 byte digests.
  - [x] Implement unit tests validating authentic vs. tampered package signatures.
- [x] **1.3 Safe Archive Unpacker (`:nanokernel-core`):**
  - [x] Implement `PackageExtractor` with canonical path Zip Slip protection.
  - [x] Enforce POSIX `0700` private storage permissions under `context.filesDir/nanokernel/apps/{appId}/{version}/`.
- [x] **1.4 Virtual Origin Asset Loader (`:nanokernel-core`):**
  - [x] Configure `WebViewAssetLoader` with `InternalAppPathHandler` mapped to the per-app origin `https://{label}.internal/` (moved off the shared `https://nanokernel.internal/{appId}/` path scheme after v0.2.0).
  - [x] Implement `shouldInterceptRequest` handler ensuring strict Same-Origin Policy (SOP) isolation and CSP headers (`createMiniAppAssetLoader`; WebViewClient wiring lands with `NanoKernelWebView` in Phase 3).
- [x] **1.5 Verify-Before-Write Installer (`:nanokernel-core`):** `NapPackageInstaller` verifies signature + `assetDigest` in memory, rejects unexpected/duplicate entries and oversized archives, then stages and renames into `{appId}/{version}/`.

### Phase 2: Zero-Reflection Native Bridge Engine & Coroutine Concurrency
- [x] **2.1 JSON-RPC 2.0 Protocol & Serialization (`:nanokernel-bridge`):**
  - [x] Define immutable data structures for `JsonRpcRequest`, `JsonRpcResponse`, and `JsonRpcError`.
  - [x] Implement JSON parser/serializer using `org.json` (`JsonRpcCodec`, 1 MB payload cap).
- [x] **2.2 Pre-Compiled Action Router (`:nanokernel-bridge`):**
  - [x] Implement `BridgeRouter` backed by `ConcurrentHashMap<String, BridgeActionHandler>` (`ActionRouter`).
  - [x] Implement Coroutine Dispatcher offloading via injected `BridgeDispatchers` (`compute` / `io`) to protect Android UI thread.
  - [x] Build response callback dispatcher (`BridgeTransport`): `JavaScriptReplyProxy` or `evaluateJavascript` on `Dispatchers.Main`.
- [x] **2.3 Client-Side Bridge Assets (`nanokernel-bridge/src/main/assets`):**
  - [x] Write `nanokernel_bridge.js` wrapper providing `window.NanoKernel.invoke()` and `window.NanoKernel.on()`, plus `nanokernel_bridge.d.ts`.
  - [x] Implement Promise-tracking map (30 s timeout) and event listener multiplexer.
- [x] **2.4 Essential Native Action Handlers:**
  - [x] Implement `Device.getInfo` and `Device.getBatteryStatus`.
  - [x] Implement `Storage.getItem`, `Storage.setItem`, and `Storage.removeItem` (scoped per `appId`).
  - [x] Implement `Navigation.setTitle` and `Navigation.closeApp`.

### Phase 3: Sandboxing, Permission Broker & Lifecycle State Machine
- [x] **3.1 Dynamic Permission Broker (`:nanokernel-security`):**
  - [x] Implement `manifest.json` parser extracting declared capability scopes (closed scope catalogue; unknown scopes rejected at install).
  - [x] Implement `PermissionBroker` checking declared scope, cached consent, and Android system permissions (`brokerPermissionGate` wires it into the router; `SecureStorage.*` is the first gated action family).
  - [x] Create composable Jetpack Compose BottomSheet dialog for host user authorization prompts (`ConsentBottomSheet` + `ComposeConsentPrompter` in `:app`).
- [x] **3.2 Lifecycle Finite State Machine (`:nanokernel-core`):**
  - [x] Implement `MiniAppState` state transitions (`Uninitialized` $\to$ `Launching` $\to$ `Visible` $\to$ `Background` $\to$ `Terminating` $\to$ `Destroyed`) as the pure `transition` function, plus `WebViewMiniAppContainer` with `hardenWebView` and the `NanoKernelWebViewClient` navigation lock.
  - [x] Bind host Activity lifecycle events (`onResume`, `onPause`, `onDestroy`) to bridge events (`onAppShow`, `onAppHide`, `onAppTerminate`) via `MiniAppLifecycleObserver`.
- [x] **3.3 LRU Memory Watchdog & Eviction (`:nanokernel-core`):**
  - [x] Implement `LruContainerPool` with configurable instance ceiling (default: 3).
  - [x] Register `ComponentCallbacks2.onTrimMemory` listener to evict backgrounded containers under memory pressure (`MiniAppEngine`).

### Phase 4: Developer Tooling, Host App Showcase & Integration Verification
- [ ] **4.1 Developer CLI Tooling (`tooling/nanopack`):**
  - [ ] Implement CLI utility in TypeScript with `@noble/ed25519` and `archiver`.
  - [ ] Implement `nanopack init`, `nanopack build`, `nanopack sign`, and `nanopack pack`.
- [ ] **4.2 Demo Mini-App (Coffee Ordering Micro-Frontend):**
  - [ ] Build offline HTML5/JS/Tailwind sample app showcasing product catalogue, location check, and simulated checkout.
  - [ ] Bundle and sign demo into `coffee-shop.nap`.
- [ ] **4.3 Host Super-App Integration (`:app`):**
  - [ ] Implement Host Shell Activity with Compose TopBar, Mini-App container frame, and launcher grid.
  - [ ] Verify end-to-end package download, Ed25519 verification, virtual origin loading, and native bridge calls.
- [ ] **4.4 Performance & Security Test Suite:**
  - [ ] Unit tests for Ed25519 crypto verification, Zip Slip guard, and JSON-RPC router (100% pass rate).
  - [ ] Microbenchmarks verifying bridge round-trip latency $< 5\text{ms}$.

---

## 9. Android 15 / 16 Platform Readiness & Modern Standards (2026 Alignment)

NanoKernel Mobile is engineered and verified against the latest Google Android runtime standards:

1. **16 KB Memory Page Size Compatibility (Android 15+ NFR):**
   - Android 15 introduces mandatory 16 KB memory page alignment for native ELF binaries (`.so`).
   - NanoKernel uses pure Kotlin/Java architecture with zero custom JNI/C++ libraries, making the engine natively 100% compliant with 16 KB page-size devices with zero risk of SIGSEGV crashes.
2. **Target SDK 35 Edge-to-Edge & Window Insets Enforcement:**
   - Android 15 enforces edge-to-edge drawing by default.
   - The Host Super-App shell and container viewport handle `WindowInsetsCompat` / `Modifier.windowInsetsPadding()` so Mini-App top bars and navigation controls never clip beneath system status bars or gesture navigation handles.
3. **Predictive Back Navigation (`OnBackInvokedCallback`):**
   - Integrates with Android 14+ / Android 15 Predictive Back system.
   - When the user initiates a back gesture:
     - If `webView.canGoBack()`, the container navigates back within the Mini-App DOM history (`webView.goBack()`).
     - Otherwise, it invokes the host container's dismiss / hide flow (`onAppHide` $\to$ `onAppTerminate`).
4. **R8 Full-Mode Obfuscation Resilience:**
   - Because all bridge actions are routed via pre-compiled `ConcurrentHashMap<String, BridgeActionHandler>` without string-based reflection, ProGuard/R8 Full-Mode aggressive tree shaking and identifier renaming cannot break bridge method dispatching. Zero custom `-keepclassmembers` rules are required.

---
- **Status:** Complete Technical Specification Documented.
- **Approval Gate:** Awaiting Human Architect Review before executing Phase 1 Implementation.
