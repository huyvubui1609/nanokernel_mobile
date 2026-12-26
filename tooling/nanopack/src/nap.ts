import * as ed from '@noble/ed25519';
import archiver from 'archiver';
import { spawnSync } from 'node:child_process';
import { createHash, createPrivateKey, generateKeyPairSync } from 'node:crypto';
import { createWriteStream, cpSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, resolve, sep } from 'node:path';

// @noble/ed25519 needs a SHA-512 implementation for its sync API; node:crypto provides it.
ed.etc.sha512Sync = (...m) => new Uint8Array(createHash('sha512').update(ed.etc.concatBytes(...m)).digest());

/** Path the engine serves the bridge runtime at (BridgeScript.FALLBACK_PATH in :nanokernel-bridge). */
export const BRIDGE_TAG = '<script src="/__nanokernel/bridge.js"></script>';
export const MANIFEST = 'manifest.json';
export const SIGNATURE = 'signature.sig';
export const DIST = 'dist';

// Mirrors MiniAppManifest.parse in :nanokernel-core so packaging errors surface before signing.
const SAFE_SEGMENT = /^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$/;
const SCOPES = new Set(['scope.camera', 'scope.location', 'scope.biometrics', 'scope.storage.secure']);
// Same rule as InternalAppPathHandler.HOST: the engine drops any allowedDomains value that fails it from CSP connect-src.
const HOST = /^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$/;
// Fixed timestamp so the same inputs always produce the same archive bytes.
const ZIP_DATE = new Date('2026-01-01T00:00:00Z');

export interface Manifest {
  appId: string;
  version: string;
  versionCode: number;
  name: string;
  entry?: string;
  permissions?: string[];
  network?: { allowedDomains?: string[] };
  assetDigest?: string;
  [key: string]: unknown;
}

export const sha256Hex = (data: Uint8Array | string): string => createHash('sha256').update(data).digest('hex');

// Mirrors MiniAppManifest.isSafeRelativePath: rejects traversal, backslashes, NUL and newlines (assetDigest framing).
function isSafeRelativePath(path: string): boolean {
  return !path.includes('\\') && !path.includes('\0') && !path.includes('\n') && !path.includes('\r') &&
    path.split('/').every((s) => s.length > 0 && s !== '.' && s !== '..');
}

/** Every file under [dir], keyed by its `/`-separated path relative to [dir]. */
export function readTree(dir: string): Map<string, Buffer> {
  const files = new Map<string, Buffer>();
  const walk = (current: string) => {
    for (const entry of readdirSync(current, { withFileTypes: true })) {
      const full = join(current, entry.name);
      if (entry.isDirectory()) walk(full);
      else if (entry.isFile()) {
        const rel = relative(dir, full).split(sep).join('/');
        if (!isSafeRelativePath(rel)) throw new Error(`Invalid asset path: ${JSON.stringify(rel)}`);
        files.set(rel, readFileSync(full));
      }
    }
  };
  walk(dir);
  return files;
}

/**
 * SDD §3.2 `assetDigest`: lines `"<sha256hex(content)>  <path>\n"` sorted by path in UTF-16 code-unit order
 * (JS default sort, Kotlin String.compareTo), then lowercase SHA-256 hex of the UTF-8 listing.
 */
export function computeAssetDigest(assets: Map<string, Uint8Array>): string {
  const listing = [...assets.keys()].sort().map((path) => `${sha256Hex(assets.get(path)!)}  ${path}\n`).join('');
  return sha256Hex(Buffer.from(listing, 'utf8'));
}

/** Raw 64-byte Ed25519 signature over SHA-256(manifest bytes), as NapPackageInstaller verifies it. */
export function signManifest(manifestBytes: Uint8Array, seed: Uint8Array): Uint8Array {
  return ed.sign(createHash('sha256').update(manifestBytes).digest(), seed);
}

export function verifyManifest(manifestBytes: Uint8Array, signature: Uint8Array, publicKey: Uint8Array): boolean {
  return ed.verify(signature, createHash('sha256').update(manifestBytes).digest(), publicKey);
}

/** 32-byte seed from a PKCS#8 Ed25519 private key PEM (`openssl genpkey -algorithm ed25519` or `nanopack keygen`). */
export function readPrivateKeyPem(pem: string): Uint8Array {
  const key = createPrivateKey(pem);
  if (key.asymmetricKeyType !== 'ed25519') throw new Error(`Expected an Ed25519 key, got ${key.asymmetricKeyType}`);
  const jwk = key.export({ format: 'jwk' });
  return new Uint8Array(Buffer.from(jwk.d as string, 'base64url'));
}

export const publicKeyOf = (seed: Uint8Array): Uint8Array => ed.getPublicKey(seed);

/**
 * Writes a new private key PEM and its raw 32-byte public key (the format the host app embeds).
 * Refuses to replace either file unless [force] is set: a replaced signing key cannot be recovered, and every host
 * that trusts the old public key then rejects new packages.
 */
export function keygen(privatePemPath: string, publicKeyPath: string, force = false): void {
  const existing = [privatePemPath, publicKeyPath].find((path) => existsSync(path));
  if (existing && !force) throw new Error(`${existing} already exists. Pass --force to replace the key.`);
  const { privateKey } = generateKeyPairSync('ed25519');
  const pem = privateKey.export({ format: 'pem', type: 'pkcs8' }) as string;
  // --force removes the old files instead of overwriting them: `mode` only applies to a file that is created, so an
  // overwritten PEM would keep the old file's permissions, which may let other users read it.
  if (force) for (const path of [privatePemPath, publicKeyPath]) rmSync(path, { force: true });
  // 'wx' fails if the file appeared since the check or the removal above, so a key is never written into a file
  // this call did not create.
  mkdirSync(dirname(privatePemPath), { recursive: true });
  writeFileSync(privatePemPath, pem, { mode: 0o600, flag: 'wx' });
  mkdirSync(dirname(publicKeyPath), { recursive: true });
  writeFileSync(publicKeyPath, publicKeyOf(readPrivateKeyPem(pem)), { flag: 'wx' });
}

/**
 * Adds [BRIDGE_TAG] as the first element of `<head>` so it runs before app scripts. No-op if already present.
 * HTML5 lets a page omit `<head>`: the tag then goes first, after a leading doctype so the page stays in standards mode.
 */
export function injectBridgeTag(html: string): string {
  if (html.includes(BRIDGE_TAG)) return html;
  const head = /<head(\s[^>]*)?>/i.exec(html); // not <header>
  if (head) {
    const at = head.index + head[0].length;
    return `${html.slice(0, at)}\n  ${BRIDGE_TAG}${html.slice(at)}`;
  }
  return html.replace(/^(\s*<!doctype[^>]*>)?/i, (doctype) => `${doctype}${BRIDGE_TAG}\n`);
}

export function readManifest(project: string): Manifest {
  return JSON.parse(readFileSync(join(project, MANIFEST), 'utf8')) as Manifest;
}

export function validateManifest(m: Manifest, assets: Map<string, unknown>): void {
  const entry = m.entry ?? 'index.html';
  const fail = (msg: string) => {
    throw new Error(`manifest.json: ${msg}`);
  };
  if (typeof m.appId !== 'string' || !SAFE_SEGMENT.test(m.appId)) fail(`invalid appId ${m.appId}`);
  if (typeof m.version !== 'string' || !SAFE_SEGMENT.test(m.version)) fail(`invalid version ${m.version}`);
  if (!Number.isInteger(m.versionCode)) fail('versionCode must be an integer');
  if (typeof m.name !== 'string' || m.name.length === 0) fail('name is required');
  const unknown = (m.permissions ?? []).find((s) => !SCOPES.has(s));
  if (unknown !== undefined) fail(`unknown permission scope ${JSON.stringify(unknown)}`);
  const insecure = (m.network?.allowedDomains ?? []).find((d) => typeof d !== 'string' || !HOST.test(d.toLowerCase()));
  if (insecure !== undefined) fail(`allowedDomains must be bare host names, got ${JSON.stringify(insecure)}`);
  if (typeof entry !== 'string' || !isSafeRelativePath(entry)) fail(`invalid entry ${JSON.stringify(entry)}`);
  if (!assets.has(entry)) fail(`entry ${entry} not found in ${DIST}/`);
}

/** Runs the project's `build` script if it has one (it must write `dist/`), else copies `src/` to `dist/`. Then injects the bridge tag. */
export function build(project: string): void {
  const dist = join(project, DIST);
  const pkgPath = join(project, 'package.json');
  const hasScript = existsSync(pkgPath) && JSON.parse(readFileSync(pkgPath, 'utf8')).scripts?.build;
  if (hasScript) {
    const run = spawnSync('npm', ['run', 'build'], { cwd: project, stdio: 'inherit', shell: process.platform === 'win32' });
    if (run.status !== 0) throw new Error(`npm run build failed with exit code ${run.status}`);
  } else {
    rmSync(dist, { recursive: true, force: true });
    cpSync(join(project, 'src'), dist, { recursive: true });
  }
  const entry = readManifest(project).entry ?? 'index.html';
  if (typeof entry !== 'string' || !isSafeRelativePath(entry)) {
    throw new Error(`manifest.json: invalid entry ${JSON.stringify(entry)}`);
  }
  const entryPath = resolve(dist, entry);
  if (!entryPath.startsWith(resolve(dist) + sep)) throw new Error(`manifest.json: entry escapes ${DIST}/`);
  if (!existsSync(entryPath)) throw new Error(`Entry ${entryPath} was not produced by the build`);
  writeFileSync(entryPath, injectBridgeTag(readFileSync(entryPath, 'utf8')));
}

/** Writes `assetDigest` into the project manifest.json and `signature.sig` next to it. Returns the digest. */
export function sign(project: string, seed: Uint8Array): string {
  const assets = readTree(join(project, DIST));
  const manifest = readManifest(project);
  validateManifest(manifest, assets);
  manifest.assetDigest = computeAssetDigest(assets);
  const bytes = Buffer.from(JSON.stringify(manifest, null, 2) + '\n', 'utf8');
  writeFileSync(join(project, MANIFEST), bytes);
  writeFileSync(join(project, SIGNATURE), signManifest(bytes, seed));
  return manifest.assetDigest;
}

/**
 * Zips manifest.json, signature.sig and dist/ as assets/ in sorted order. Runs the installer's two checks first, so a
 * package that is stale (dist/ or manifest.json edited after signing) or signed by a key other than [publicKey]
 * (the raw 32-byte key the host trusts) fails here and not on the device.
 */
export async function pack(project: string, output: string, publicKey: Uint8Array): Promise<void> {
  const assets = readTree(join(project, DIST));
  const manifestBytes = readFileSync(join(project, MANIFEST));
  const manifest = JSON.parse(manifestBytes.toString('utf8')) as Manifest;
  if (manifest.assetDigest !== computeAssetDigest(assets)) {
    throw new Error(`${DIST}/ changed since signing (assetDigest mismatch). Run nanopack sign again.`);
  }
  const signature = readFileSync(join(project, SIGNATURE));
  if (!verifyManifest(manifestBytes, signature, publicKey)) {
    throw new Error(`${SIGNATURE} does not match ${MANIFEST} for this public key. Run nanopack sign again.`);
  }
  mkdirSync(dirname(output), { recursive: true });

  const archive = archiver('zip', { zlib: { level: 9 } });
  const done = new Promise<void>((resolve, reject) => {
    const out = createWriteStream(output);
    out.on('close', resolve);
    out.on('error', (err) => {
      archive.abort();
      reject(err);
    });
    archive.on('error', reject);
    archive.pipe(out);
  });
  archive.append(manifestBytes, { name: MANIFEST, date: ZIP_DATE });
  archive.append(signature, { name: SIGNATURE, date: ZIP_DATE });
  for (const path of [...assets.keys()].sort()) archive.append(assets.get(path)!, { name: `assets/${path}`, date: ZIP_DATE });
  await Promise.all([done, archive.finalize()]);
}

/** Vanilla HTML/CSS/JS scaffold. No inline scripts or CDN: the engine CSP allows only `script-src 'self'`. */
export function init(project: string, appId: string, name: string): void {
  if (existsSync(join(project, MANIFEST))) throw new Error(`${project} already contains ${MANIFEST}`);
  const manifest: Manifest = {
    appId,
    version: '1.0.0',
    versionCode: 1,
    name,
    entry: 'index.html',
    permissions: [],
    network: { allowedDomains: [] }
  };
  const files: Record<string, string> = {
    [MANIFEST]: JSON.stringify(manifest, null, 2) + '\n',
    '.gitignore': `${DIST}/\n${SIGNATURE}\n`,
    'src/index.html': `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>${name}</title>
  <link rel="stylesheet" href="app.css">
  <script src="app.js" defer></script>
</head>
<body>
  <main>
    <h1>${name}</h1>
    <p id="device">Connecting to the host...</p>
  </main>
</body>
</html>
`,
    'src/app.css': `body { font-family: system-ui, sans-serif; margin: 0; padding: 16px; }\n`,
    'src/app.js': `// window.NanoKernel is provided by the host (see nanokernel_bridge.d.ts in :nanokernel-bridge).
NanoKernel.invoke('Device.getInfo').then(
  (info) => { document.getElementById('device').textContent = 'Android ' + info.osVersion + ', kernel ' + info.kernelVersion; },
  (err) => { document.getElementById('device').textContent = 'Bridge error ' + err.code + ': ' + err.message; }
);
`
  };
  for (const [path, content] of Object.entries(files)) {
    mkdirSync(dirname(join(project, path)), { recursive: true });
    writeFileSync(join(project, path), content);
  }
}
