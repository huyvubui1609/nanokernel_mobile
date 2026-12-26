# AGENTS.md — NanoKernel Mobile Platform

> **Operating guidelines, architectural boundaries, and development rules for AI Agents working on `nanokernel_mobile`.**  
> Every interaction, architectural proposal, and code modification must strictly adhere to the standards outlined below, [BRD.md](BRD.md), and [SDD.md](SDD.md).

---

## 1. Project Vision & Core Commandments

**NanoKernel Mobile** (`NANOKERNEL-MOBILE-V1`) is a source-available, non-commercial (PolyForm Noncommercial 1.0.0), ultra-lightweight (< 850 KB), zero-reflection **Mini-App Container Engine & Secure Native Bridge for Android Super-Apps**. It enables any standard Android application to dynamically host, sandbox, execute, and manage decoupled, web-standard micro-frontends (Mini-Apps built with React, Vue, Svelte, or vanilla JS/HTML5) with native-level performance and hardware protection.

### ⚠️ Strict Architectural Commandments:

1. **Zero-Reflection Guarantee (NFR-BRG-02):**
   - **Never** use Java/Kotlin reflection (`Method.invoke()`, `Class.forName()`, `KCallable`) in the Native Bridge.
   - All method routing must utilize compile-time pre-registered hash maps (`ConcurrentHashMap<String, BridgeActionHandler>`) to guarantee sub-5ms round-trip latency and total immunity against Proguard/R8 obfuscation breakages.
2. **Same-Origin Policy (SOP) Virtual Origin Isolation (FR-SEC-01):**
   - **Never** load Mini-Apps via `file:///` or `content://` schemes.
   - All assets must be intercepted and served strictly via `WebViewAssetLoader` over an isolated per-app internal origin:
     $$\text{Origin: } \texttt{https://\{label\}.internal/}, \quad \text{label} = \text{first 32 hex of SHA-256(appId)}$$
   - Compute origins only through `MiniAppOrigin.of(appId)` / `MiniAppOrigin.host(appId)` (`:nanokernel-bridge`). **Never** serve two Mini-Apps from the same origin or by path under a shared host.
   - Hosts sit directly under the `.internal` TLD. **Never** add a shared parent label (e.g. `{label}.nanokernel.internal`): Chromium would treat it as one site and let a `Domain=` cookie reach every Mini-App (verified by `CookieIsolationTest`).
   - DOM Storage (LocalStorage, IndexedDB) and Cookies must be strictly scoped to `{appId}`; the per-app origin is what enforces this.
   - The native bridge is bound to the app's origin: identity comes from the native `BridgeContext`, never from JS, and is never available on another app's origin.
3. **Cryptographic Trust Gate & Atomic Verification (FR-PKG-01 & FR-PKG-02):**
   - **Never** write package bytes to execution directories before verifying digital signatures.
   - Packages (`.nap`) must be validated in-memory via Ed25519 signature checking over the SHA-256 manifest digest.
   - Unpacking must enforce canonical path validation against **Zip Slip** attacks and set private POSIX `0700` permissions (`context.filesDir/nanokernel/apps/{appId}/{version}/`).
4. **Bounded Heap & LRU Memory Watchdog (FR-LIF-02 & NFR-MEM):**
   - Active heap memory per Mini-App must remain bounded ($< 18\text{ MB}$ baseline).
   - In-memory running Mini-Apps must be managed by an LRU container pool (maximum 3 concurrent instances).
   - The engine must listen to `ComponentCallbacks2.onTrimMemory()` and automatically evict backgrounded Mini-Apps in least-recently-used order under memory pressure.
5. **Strict Coroutine Thread Isolation (FR-BRG-02 & NFR-PERF):**
   - Web `@JavascriptInterface` bridge callbacks execute on private `JavaBridge` threads.
   - Workloads must immediately offload to `Dispatchers.Default` (compute) or `Dispatchers.IO` (disk/network).
   - Return payloads must dispatch back into WebView via `evaluateJavascript` strictly on `Dispatchers.Main`.
6. **3-Stage Granular Permission Broker (FR-SEC-02):**
   - Privileged hardware capabilities (Camera, Location, Biometrics, Secure Storage) must pass through:
     1. Pre-declaration check in Mini-App `manifest.json`.
     2. Host user explicit consent via native bottom-sheet prompt.
     3. Android OS runtime permission check (`checkSelfPermission`).

---

## 2. Coding Philosophy (Ponytail — Lazy Senior Dev Mode)

Adopt the **Ponytail** engineering ethos: *The best code is the code never written. Solve the entire problem with the minimum amount of new code.*

- **YAGNI (You Aren't Gonna Need It):** Reject over-engineering. Skip unrequested abstractions, factories, and wrapper layers when the Android SDK or Kotlin Standard Library already provides a straightforward solution.
- **Shortest Working Diff:** Aim for the minimal diff that completely satisfies the scope—including updating affected callers, tests, and configurations.
- **No Speculative Code:** Do not write boilerplate, helper functions, or parameters "for the future."
- **Standard Library First:** Platform and standard library primitives beat custom hand-rolled utilities.
- **Explicit Shortcut Tracking:** If an intentional shortcut or interim limitation is taken, always annotate it with:
  `// shortcut: <the limit>, <when to upgrade>`
- **Concise Reporting:** Conclude every response with 1–2 plain sentences stating what was skipped or unverified and any technical risk the user must know.

---

## 3. UI/UX Standards for Host Super-App Shell & Mini-App Viewport
*(The 3-Skill Triumvirate: `/ui-ux-pro-max`, `/hallmark`, `/impeccable`)*

All UI design and implementation across the Host Super-App (`:app`) and Sample Mini-Apps must adhere to the following 3-pillar synergy:

### Pillar 1: Knowledge & Design System Tokens (`/ui-ux-pro-max`)
- **Theme:** Clean Native Super-App Interface (Material 3).
  - Primary Surface: Light/Dark adaptive Material 3 theme.
  - Container Chrome: Lightweight top app bar displaying Mini-App title, secure origin indicator, and quick close/menu action.
  - Interactive Targets: Strictly $\ge 48\times 48\text{dp}$ touch targets on Android devices.
  - Accessibility: Minimum contrast ratio of $\ge 4.5:1$ (WCAG 2.1 AA) across all text and interactive borders.

### Pillar 2: Anti-Slop Layout Craftsmanship 0 → 1 (`/hallmark`)
- **Banned AI Tropes:**
  - **NO** generic purple-to-blue gradient cards.
  - **NO** nested cards-inside-cards or nested rounded containers.
  - **NO** decorative emoji icons, faux badges, or middle-dot meta strings.
- **Functional Density:**
  - Clean above-the-fold visual hierarchy in Host launcher grid.
  - High-performance viewport transition when launching or switching Mini-Apps without jank or white-flash.

### Pillar 3: Direction, Hardening & Quality Gates 1 → N (`/impeccable`)
- **Tuning Verbs:**
  - `bolder`: Primary action controls (Launch Mini-App, Confirm Permission, Order Coffee).
  - `quieter`: Secondary telemetry (package version, signature digest hash, memory footprint).
- **State Hardening (`harden`):**
  - Explicit handling for package download failures, signature verification errors, permission denial states, and network offline mode.
- **Quality Gates:**
  - Audit interfaces using Nielsen Heuristics (`critique`) and accessibility/performance checks (`audit`) before marking UI tasks complete.

---

## 4. Architectural Multi-Module Directory Layout

```
nanokernel_mobile/
├── app/                          # Sample Host Super-App Showcase (Jetpack Compose / Material3)
│   ├── src/main/kotlin/io/nanokernel/sample/
│   │   ├── ui/                   # Host Navigation, Mini-App Grid Launcher, Permission BottomSheet
│   │   └── SampleHostActivity.kt # Main Host Shell Activity
│   └── src/main/assets/fixtures/ # Sample Pre-Signed .nap Bundles for Testing
├── nanokernel-core/              # Container Engine, Asset Loader, Lifecycle FSM & LRU Pool
│   └── src/main/kotlin/io/nanokernel/core/
│       ├── loader/               # WebViewAssetLoader & InternalAppPathHandler (Virtual Origin)
│       ├── package/              # Safe PackageExtractor, ZipSlip Validator, Manifest Parser
│       ├── lifecycle/            # MiniAppState FSM, Activity Lifecycle Bridge Sync
│       ├── pool/                 # LruContainerPool & onTrimMemory Watchdog
│       └── view/                 # NanoKernelWebView & WebSettings Hardener
├── nanokernel-bridge/            # Zero-Reflection Native Bridge Engine
│   ├── src/main/kotlin/io/nanokernel/bridge/
│   │   ├── protocol/             # JSON-RPC 2.0 Request, Response & BridgeError Models
│   │   ├── router/               # Pre-compiled ConcurrentHashMap ActionRouter + SharedFlow events
│   │   ├── transport/            # WebMessageListener / JavascriptInterface transport, MiniAppOrigin
│   │   └── handler/              # Core Handlers (Device, Storage, Navigation)
│   └── src/main/assets/          # nanokernel_bridge.js client runtime + .d.ts (single source of truth)
├── samples/                      # Source and dist assets for demo Mini-Apps
│   ├── coffee-shop/              # Coffee Mini-App 1.0.8
│   └── hello/                    # Hello Mini-App 1.0.1
├── nanokernel-security/          # Cryptographic Primitives & Permission Broker
│   └── src/main/kotlin/io/nanokernel/security/
│       ├── crypto/               # Ed25519 Signature Verifier & SHA-256 Digest Calculator
│       └── permission/           # PermissionBroker, Scope Validator & Encrypted Consent Store
├── tooling/
│   └── nanopack/                 # Mini-App Bundler & Ed25519 Signer CLI (Node.js / TypeScript)
│       ├── src/                  # CLI Commands (init, build, sign, pack)
│       └── package.json          # Node Tooling Manifest (@noble/ed25519, archiver, commander)
├── docs/
│   └── verification/phase4.md    # Real-device verification record
├── gradle/
│   └── libs.versions.toml        # Gradle Centralized Version Catalog
├── build.gradle.kts              # Root Multi-Project Gradle Configuration
├── settings.gradle.kts           # Monorepo Module Declarations
├── .gitattributes                # LF Line-ending Normalization & Binary Attributes
├── .gitignore                    # Clean Multi-Module Repository Exclusions
├── AGENTS.md                     # Universal AI Agent Operating Instructions (This file)
├── BRD.md                        # Business Requirements Document
└── SDD.md                        # Solution Design Document
```

---

## 5. Codebase Intelligence & Navigation (CodeGraph & Graphify — MANDATORY)

> ⚠️ **TOKEN PRESERVATION & CONTEXT INTEGRITY (MANDATORY TOKEN-SAVING CONSTRAINTS):**  
> This project is fully indexed with **CodeGraph** (AST Symbol-level) and **Graphify** (Macro-Architecture/Community Graph).  
> AI Agents are **STRICTLY PROHIBITED** from executing mass file reads (`read_file` loops) or unstructured shell greps (`Select-String` / `grep`) before consulting the knowledge graphs!

### 🎯 Tool Usage Guidelines:

1. **Symbol-Level Source Navigation $\rightarrow$ MANDATORY CodeGraph:**
   - When inspecting classes, methods, callers, callees, action registration, or data contracts:
     - Use MCP tool: `codegraph_explore` (returns verbatim source + call paths in a single turn).
     - Or CLI: `codegraph explore "<symbol or question>"`, `codegraph callers "<symbol>"`, `codegraph callees "<symbol>"`.
   - Saves 90–95% of token consumption compared to reading raw files manually.

2. **Macro-Architecture & Module Relationships $\rightarrow$ MANDATORY Graphify:**
   - When designing new features or assessing cross-module dependencies across `:nanokernel-*`:
     - Use CLI: `graphify query "<question or feature>"`.
     - Find shortest path between two concepts: `graphify path "<NodeA>" "<NodeB>"`.
     - Or review the architectural summary report: `graphify-out/GRAPH_REPORT.md` (detects God nodes, cyclic imports).

---

### 🔄 Phase Lifecycle Synchronization Strategy (Start vs End of Phase):

| Stage | Mandatory Action | Purpose & Resource Optimization |
| :--- | :--- | :--- |
| **PHASE KICKOFF** *(Research & Scope Analysis)* | **READ / QUERY EXISTING INDEX ONLY**<br>• Run `graphify query` for the macro picture.<br>• Run `codegraph explore` to locate target symbols. | **DO NOT REBUILD.** Saves 100% scanning overhead since the index from the prior phase is already synchronized with `main`. |
| **DURING DEVELOPMENT** *(Implementation)* | Leverage current index.<br>Only execute `codegraph sync .` upon substantial file restructuring. | Maintain focus on the shortest working diff (Ponytail mode). |
| **PHASE MILESTONE GATE** *(Closing Phase)* | **MANDATORY SYNCHRONIZATION:**<br>```powershell<br>codegraph sync .<br>graphify update .<br>``` | **Lock Architectural Snapshot:** Refreshes AST and dependency graphs corresponding to the milestone release tag; catches architectural drift before phase sign-off. |

---

### 🛡️ 3-Tier Compliance Enforcement:
1. **Tier 1 (Antigravity Global Prompt):** When a `.codegraph/` directory exists at repo root, system rules mandate: *"reach for CodeGraph BEFORE grep/find or reading files"*.
2. **Tier 2 (Project Guidelines `AGENTS.md`):** Strict ban on blind mass file reads defined in Section 5.
3. **Tier 3 (Quality & Hygiene Gate):** Repository integrity verification ensuring `.gitignore` prevents graph caches from leaking into git history.

---

## 6. Verification & Quality Assurance Workflow

Before signing off on any code change or finishing a task, execute the quality gate:

```powershell
# Compile and run unit tests across all modules
./gradlew test

# Run Android Lint & Static Analysis
./gradlew lint
```

- **Zero-Tolerance Quality Gate:** `./gradlew test` and `./gradlew lint` must pass with **0 errors and 0 warnings** (`BUILD SUCCESSFUL`).
- **Self-Checking Logic:** Every cryptographic verification step, Zip Slip check, JSON-RPC router dispatch, and lifecycle state transition must have a focused unit test.

### 🌿 Solo Git Workflow (Trunk-Based, Spikes & Milestone Tags)

NanoKernel Mobile is maintained as a focused solo project without external contributors, rejecting complex GitFlow, intermediate `develop` branches, and self-approved Pull Requests:

1. **Trunk-Based on `main`:**
   - Commit directly to `main` **ONLY AFTER** fully completing and passing the **MANDATORY 4-STEP GATE** below.
   - Use clear conventional commit messages:
     - `feat(security): implement ed25519 signature verification engine`
     - `feat(core): add webview asset loader with virtual origin sop`
     - `feat(bridge): implement zero-reflection pre-compiled action router`
     - `fix(core): prevent zip slip path traversal in package extractor`
2. **Spike Branches for High-Risk Exploration:**
   - When attempting volatile or research-heavy prototypes (e.g. experimental WebView features or custom bridge transports), branch off:
     ```bash
     git checkout -b spike/<feature-name>
     ```
   - **Success:** Fast-forward or squash merge into `main` after passing the quality gate, then delete the spike branch.
   - **Failure / Dead End:** Discard and delete the branch immediately with zero collateral damage to `main`.
3. **Milestone Tagging (Semantic Versioning):**
   - Upon completing each architectural Phase or major deliverable, create an annotated tag with clean SemVer (`v0.1.0`, `v0.2.0`, `v0.3.0`, etc. — **NEVER** append `-phaseN` suffixes):
     ```bash
     # Phase 1: Security & Packaging Pipeline
     git tag -a v0.1.0 -m "Milestone: Phase 1 Security, Crypto Verification & Asset Loader completed"

     # Phase 2: Zero-Reflection Native Bridge
     git tag -a v0.2.0 -m "Milestone: Phase 2 Zero-Reflection Native Bridge Engine completed"

     # Phase 3: Sandboxing, Permission Broker & Lifecycle
     git tag -a v0.3.0 -m "Milestone: Phase 3 Sandboxing, Permission Broker & Lifecycle FSM completed"

     # Phase 4: Developer Tooling & Super-App Showcase
     git tag -a v0.4.0 -m "Milestone: Phase 4 Developer Tooling & Host Showcase completed"
     ```

### 🔒 Mandatory 4-Step Gate (Before any `git commit` or `git push`):

1. **Step 1: Quality Gate:**
   - Run `./gradlew test` and `./gradlew lint`. Must pass with 100% test success and zero errors.
2. **Step 2: Ponytail Review & Audit (`/ponytail-review` & `/ponytail-audit`):**
   - Verify shortest working diff, check callers/callees, verify `// shortcut:` annotations.
3. **Step 3: Security & Repository Hygiene (`/security-audit`):**
   - Check `.gitignore` and `git status`.
   - **NEVER** stage or commit secrets (`.env*`, `*.pem`, `*.key`, `*.keystore`, `*.jks`, `key.properties`, `local.properties`, `google-services.json`), private keys, or build caches.
4. **Step 4: Audit Transparency:**
   - Conclude the commit or push turn with a concise confirmation that all 4 checks passed.

### 🔑 Remote Git Authentication & Push Protocol (huyvubui1609)

For repositories owned by `https://github.com/huyvubui1609/*`:
- Non-interactive authentication using `$env:GITHUB_TOKEN` (or `$env:GH_TOKEN`):
  ```powershell
  $token = if ($env:GITHUB_TOKEN) { $env:GITHUB_TOKEN } else { $env:GH_TOKEN }
  $url = "https://x-access-token:$token@github.com/huyvubui1609/nanokernel_mobile.git"
  git push $url main:refs/heads/main --tags
  git fetch $url main:refs/remotes/origin/main
  ```
- **Never** write, stage, or commit raw tokens or URLs with embedded credentials into repository files or git configuration.

---

## 7. Installed Plugins, MCP Tools & Specialized Skills Arsenal

AI Agents working on NanoKernel Mobile must proactively leverage the installed toolset:

### A. Android Development & Device Hub (`android-cli-plugin`)
- **Android Device Hub:** Use `android-cli` and `android-device-hub` to run and inspect Android test apps on virtual or physical devices, inspect layout hierarchy (`android layout`), take screenshots (`android screen`), and test permission prompts via ADB.

### B. UI/UX Strategy & Layout Craftsmanship (`/ui-ux-pro-max`, `/ui-styling`, `/hallmark`, `/impeccable`, `/generative_ui`)
- **`/ui-ux-pro-max`:** Design intelligence for Material 3 Super-App tokens, density, and accessibility (WCAG AA $\ge 4.5:1$).
- **`/ui-styling`:** Token architecture, spacing scales, component styling, and theme consistency across Host Compose UI and sample Mini-Apps.
- **`/hallmark`:** Enforces anti-slop native application craftsmanship (no AI visual tropes, clean typography, authentic density).
- **`/impeccable`:** State hardening (loading states, permission bottom-sheets, network offline fallbacks, LRU eviction indicators).
- **`/generative_ui`:** Generates interactive visual telemetry, HTML architectural state charts, or memory watchdog dashboards for verification artifacts.

### C. Security & Trust Boundaries (`/security-audit`)
- **`/security-audit`:** Applied to audit cryptographic Ed25519 verification, Zip Slip path traversal mitigation, POSIX 0700 file permission enforcement, WebMessageListener / `@JavascriptInterface` bridge origin validation, Same-Origin Policy (SOP) isolation in `WebViewAssetLoader`, and JSON-RPC parameter sanitization. *(Note: NanoKernel Mobile operates strictly local/offline on-device without cloud or database services; cloud database audits such as Supabase security audits are not applicable and intentionally omitted).*

### D. Gemini API & Docs MCP (`gemini-api_gemini-api-docs`)
- Reference upstream AndroidX WebKit, Android Security Crypto, and Kotlin Coroutines documentation when evaluating container runtime patterns.
