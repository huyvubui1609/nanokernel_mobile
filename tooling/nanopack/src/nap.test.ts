import assert from 'node:assert/strict';
import { chmodSync, existsSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { inflateRawSync } from 'node:zlib';
import {
  BRIDGE_TAG,
  build,
  computeAssetDigest,
  init,
  injectBridgeTag,
  keygen,
  pack,
  publicKeyOf,
  readManifest,
  readPrivateKeyPem,
  sha256Hex,
  sign,
  signManifest,
  verifyManifest
} from './nap.js';

const enc = (s: string) => new Uint8Array(Buffer.from(s, 'utf8'));
const tempDir = () => mkdtempSync(join(tmpdir(), 'nanopack-'));

/** Minimal zip reader: entry names in central-directory order, with inflated contents. */
function unzip(bytes: Buffer): Map<string, Buffer> {
  const eocd = bytes.lastIndexOf(Buffer.from([0x50, 0x4b, 0x05, 0x06]));
  const count = bytes.readUInt16LE(eocd + 10);
  let p = bytes.readUInt32LE(eocd + 16);
  const out = new Map<string, Buffer>();
  for (let i = 0; i < count; i++) {
    const method = bytes.readUInt16LE(p + 10);
    const size = bytes.readUInt32LE(p + 20);
    const nameLen = bytes.readUInt16LE(p + 28);
    const extraLen = bytes.readUInt16LE(p + 30);
    const commentLen = bytes.readUInt16LE(p + 32);
    const local = bytes.readUInt32LE(p + 42);
    const name = bytes.toString('utf8', p + 46, p + 46 + nameLen);
    const dataStart = local + 30 + bytes.readUInt16LE(local + 26) + bytes.readUInt16LE(local + 28);
    const raw = bytes.subarray(dataStart, dataStart + size);
    out.set(name, method === 8 ? inflateRawSync(raw) : Buffer.from(raw));
    p += 46 + nameLen + extraLen + commentLen;
  }
  return out;
}

test('assetDigest matches the Kotlin golden value (NapPackageInstallerTest uses the same input)', () => {
  const assets = new Map([
    ['index.html', enc('<html>coffee</html>')],
    ['js/app.js', enc('console.log(1)')]
  ]);
  assert.equal(computeAssetDigest(assets), '08c46bd88d9969b8486deee874dc393e7a705d531212792507cff2af376ab7e6');
});

test('assetDigest sorts by UTF-16 code unit, not locale, and hashes the exact listing', () => {
  const assets = new Map([
    ['b.txt', enc('b')],
    ['B.txt', enc('B')],
    ['caf\u00e9/x.js', enc('x')],
    ['a/b.css', enc('')]
  ]);
  const listing = ['B.txt', 'a/b.css', 'b.txt', 'caf\u00e9/x.js']
    .map((p) => `${sha256Hex(assets.get(p)!)}  ${p}\n`)
    .join('');
  assert.equal(computeAssetDigest(assets), sha256Hex(Buffer.from(listing, 'utf8')));
  assert.equal(computeAssetDigest(assets), '264e1ccee7b048e7c75cfe1eaa83da570ff0cc91d551b0b5ef7c88051ec0d4c6');
});

test('sign then verify round trip, and a changed byte fails', () => {
  const dir = tempDir();
  try {
    keygen(join(dir, 'dev.pem'), join(dir, 'dev.pub'));
    const seed = readPrivateKeyPem(readFileSync(join(dir, 'dev.pem'), 'utf8'));
    const publicKey = readFileSync(join(dir, 'dev.pub'));
    assert.equal(publicKey.length, 32);
    assert.deepEqual(new Uint8Array(publicKey), publicKeyOf(seed));

    const manifest = enc('{"appId":"a"}');
    const signature = signManifest(manifest, seed);
    assert.equal(signature.length, 64);
    assert.ok(verifyManifest(manifest, signature, publicKey));
    assert.ok(!verifyManifest(enc('{"appId":"b"}'), signature, publicKey));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('bridge tag goes first in head, once', () => {
  const html = '<!doctype html><html><head lang="en"><script src="app.js"></script></head></html>';
  const injected = injectBridgeTag(html);
  assert.ok(injected.indexOf(BRIDGE_TAG) < injected.indexOf('app.js'));
  assert.ok(injected.indexOf(BRIDGE_TAG) > injected.indexOf('<head lang="en">'));
  assert.equal(injectBridgeTag(injected), injected);
  assert.ok(injectBridgeTag('<p>no head</p>').startsWith(BRIDGE_TAG));

  // <head> omitted: <header> is not <head>, and the tag must not push the doctype out of first place.
  const headless = '<!doctype html><html><body><script src="a.js"></script><header>x</header></body></html>';
  const first = injectBridgeTag(headless);
  assert.ok(first.startsWith(`<!doctype html>${BRIDGE_TAG}`));
  assert.ok(first.indexOf(BRIDGE_TAG) < first.indexOf('a.js'));
  assert.ok(first.endsWith('<header>x</header></body></html>'));
});

test('keygen refuses to replace an existing key unless forced', () => {
  const dir = tempDir();
  try {
    const pem = join(dir, 'dev.pem');
    const pub = join(dir, 'dev.pub');
    keygen(pem, pub);
    const original = readFileSync(pem, 'utf8');

    assert.throws(() => keygen(pem, pub), /already exists/);
    rmSync(pub); // the reported case: re-running to get the public key file back
    assert.throws(() => keygen(pem, pub), /already exists/);
    assert.equal(readFileSync(pem, 'utf8'), original);

    // The old PEM may be readable by others (made by another tool, or copied in). --force must not keep that mode.
    chmodSync(pem, 0o644);
    keygen(pem, pub, true);
    // Windows has no POSIX modes: chmod only toggles read-only there, and stat reports 0o666.
    if (process.platform !== 'win32') assert.equal(statSync(pem).mode & 0o777, 0o600);
    assert.notEqual(readFileSync(pem, 'utf8'), original);
    assert.deepEqual(new Uint8Array(readFileSync(pub)), publicKeyOf(readPrivateKeyPem(readFileSync(pem, 'utf8'))));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('init, build, sign and pack produce the installer layout', async () => {
  const dir = tempDir();
  try {
    const project = join(dir, 'hello');
    init(project, 'com.example.hello', 'Hello');
    keygen(join(dir, 'dev.pem'), join(dir, 'dev.pub'));
    const seed = readPrivateKeyPem(readFileSync(join(dir, 'dev.pem'), 'utf8'));

    const publicKey = readFileSync(join(dir, 'dev.pub'));

    build(project);
    const digest = sign(project, seed);
    await pack(project, join(dir, 'hello.nap'), publicKey);

    const entries = unzip(readFileSync(join(dir, 'hello.nap')));
    assert.deepEqual([...entries.keys()], [
      'manifest.json',
      'signature.sig',
      'assets/app.css',
      'assets/app.js',
      'assets/index.html'
    ]);
    const manifestBytes = entries.get('manifest.json')!;
    assert.equal(JSON.parse(manifestBytes.toString('utf8')).assetDigest, digest);
    assert.ok(verifyManifest(manifestBytes, entries.get('signature.sig')!, readFileSync(join(dir, 'dev.pub'))));
    assert.ok(entries.get('assets/index.html')!.toString('utf8').includes(BRIDGE_TAG));
    const assets = new Map([...entries].filter(([k]) => k.startsWith('assets/')).map(([k, v]) => [k.slice(7), v]));
    assert.equal(computeAssetDigest(assets), readManifest(project).assetDigest);

    // A package signed by a key the host does not trust must not be packed.
    keygen(join(dir, 'other.pem'), join(dir, 'other.pub'));
    await assert.rejects(pack(project, join(dir, 'stale.nap'), readFileSync(join(dir, 'other.pub'))), /does not match manifest.json/);

    // A manifest edited after signing must not be packed: the signature covers its exact bytes.
    const signed = readFileSync(join(project, 'manifest.json'), 'utf8');
    writeFileSync(join(project, 'manifest.json'), signed.replace('"versionCode": 1', '"versionCode": 2'));
    await assert.rejects(pack(project, join(dir, 'stale.nap'), publicKey), /does not match manifest.json/);
    writeFileSync(join(project, 'manifest.json'), signed);

    // A change to dist/ after signing must not be packed.
    writeFileSync(join(project, 'dist', 'app.js'), 'tampered()');
    await assert.rejects(pack(project, join(dir, 'stale.nap'), publicKey), /assetDigest mismatch/);
    assert.ok(!existsSync(join(dir, 'stale.nap')));

    // P-3: an unwritable output path (such as an existing directory) rejects cleanly instead of crashing on stream error.
    build(project);
    sign(project, seed);
    await assert.rejects(pack(project, dir, publicKey));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('sign rejects a manifest the engine would reject', () => {
  const dir = tempDir();
  try {
    const project = join(dir, 'bad');
    init(project, 'com.example.bad', 'Bad');
    const m = readManifest(project);
    build(project);
    keygen(join(dir, 'k.pem'), join(dir, 'k.pub'));
    const seed = readPrivateKeyPem(readFileSync(join(dir, 'k.pem'), 'utf8'));

    for (const bad of ['scope.everything', '']) {
      writeFileSync(join(project, 'manifest.json'), JSON.stringify({ ...m, permissions: [bad] }));
      assert.throws(() => sign(project, seed), /unknown permission scope/, JSON.stringify(bad));
    }

    // The engine drops these hosts from CSP connect-src (InternalAppPathHandler.HOST), so signing them would hide the failure.
    const withDomains = (allowedDomains: unknown[]) =>
      writeFileSync(join(project, 'manifest.json'), JSON.stringify({ ...m, network: { allowedDomains } }));
    for (const host of ['api.example.com.', '-api.example.com', 'a..b', 'https://api.example.com', '', null, 0, false]) {
      withDomains([host]);
      assert.throws(() => sign(project, seed), /allowedDomains must be bare host names/, JSON.stringify(host));
    }
    // SEC-03: newlines in entry break assetDigest line framing.
    for (const entry of ['index.html\nevil', 'index.html\revil', '../escape.html']) {
      writeFileSync(join(project, 'manifest.json'), JSON.stringify({ ...m, entry }));
      assert.throws(() => sign(project, seed), /invalid entry/, JSON.stringify(entry));
    }
    withDomains(['API.Example.com', 'cdn-1.example.co']);
    assert.match(sign(project, seed), /^[0-9a-f]{64}$/);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('build rejects entry path traversal outside dist', () => {
  const dir = tempDir();
  try {
    const project = join(dir, 'trav');
    init(project, 'com.example.trav', 'Trav');
    const outside = join(dir, 'escape.html');
    writeFileSync(outside, '<html>outside</html>');
    const m = readManifest(project);
    writeFileSync(join(project, 'manifest.json'), JSON.stringify({ ...m, entry: '../../escape.html' }));
    assert.throws(() => build(project), /invalid entry/);
    assert.equal(readFileSync(outside, 'utf8'), '<html>outside</html>');
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
