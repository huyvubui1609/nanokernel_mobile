#!/usr/bin/env node
import { Command } from 'commander';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { build, init, keygen, pack, publicKeyOf, readPrivateKeyPem, sign } from './nap.js';

const program = new Command('nanopack').description('Build, sign and pack NanoKernel Mini-Apps (.nap)').version('0.4.0');
const projectOption = ['-p, --project <dir>', 'Mini-App project directory', '.'] as const;

program
  .command('init <dir>')
  .description('Scaffold a vanilla HTML/CSS/JS Mini-App')
  .requiredOption('--app-id <id>', 'appId, e.g. com.example.hello')
  .option('--name <name>', 'display name', 'Hello Mini-App')
  .action((dir: string, o: { appId: string; name: string }) => {
    init(resolve(dir), o.appId, o.name);
    console.log(`Created ${dir}`);
  });

program
  .command('build')
  .description('Produce dist/ (project build script, or copy of src/) and inject the bridge script tag')
  .option(...projectOption)
  .action((o: { project: string }) => {
    build(resolve(o.project));
    console.log('Built dist/');
  });

program
  .command('sign')
  .description('Write assetDigest into manifest.json and sign it into signature.sig')
  .requiredOption('--key <pem>', 'Ed25519 PKCS#8 private key PEM')
  .option(...projectOption)
  .action((o: { key: string; project: string }) => {
    const seed = readPrivateKeyPem(readFileSync(o.key, 'utf8'));
    const digest = sign(resolve(o.project), seed);
    console.log(`assetDigest ${digest}`);
    console.log(`publicKey ${Buffer.from(publicKeyOf(seed)).toString('hex')}`);
  });

program
  .command('pack')
  .description('Verify the signature, then zip manifest.json, signature.sig and dist/ (as assets/) into a .nap')
  .requiredOption('-o, --output <file>', 'output .nap path')
  .requiredOption('--public-key <file>', 'raw 32-byte public key the host trusts (keygen --public-out)')
  .option(...projectOption)
  .action(async (o: { output: string; publicKey: string; project: string }) => {
    await pack(resolve(o.project), resolve(o.output), readFileSync(o.publicKey));
    console.log(`Packed ${o.output}`);
  });

program
  .command('keygen')
  .description('Create a dev signing key: private PEM (keep outside the repo) and raw 32-byte public key')
  .requiredOption('--out <pem>', 'private key output path')
  .requiredOption('--public-out <file>', 'raw public key output path')
  .option('--force', 'replace existing key files (the old key cannot be recovered)')
  .action((o: { out: string; publicOut: string; force?: boolean }) => {
    keygen(resolve(o.out), resolve(o.publicOut), o.force);
    console.log(`Wrote ${o.out} and ${o.publicOut}`);
  });

program.parseAsync().catch((e: Error) => {
  console.error(`nanopack: ${e.message}`);
  process.exit(1);
});
