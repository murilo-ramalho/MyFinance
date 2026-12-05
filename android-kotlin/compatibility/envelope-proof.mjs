import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createCipheriv, createHash, randomBytes, scrypt } from 'node:crypto';
import { encryptBook, encryptEnvelope, SCRYPT_PROFILE } from '../../mobile/src/security/envelope.ts';
import { createDemoBook } from '../../mobile/src/demo/demoData.ts';

// Synthetic data and random, short-lived passwords are transferred only through stdin.
const password = randomBytes(24).toString('hex') + 'á😀';
const wrong = randomBytes(24).toString('hex');
const crypto = {
  randomBytes: n => randomBytes(n),
  deriveKey: (secret, salt) => new Promise((resolve, reject) => scrypt(secret, salt, 32, SCRYPT_PROFILE, (error, key) => error ? reject(error) : resolve(key))),
  encode: text => Buffer.from(text, 'utf8'), decode: bytes => Buffer.from(bytes).toString('utf8'),
  seal: (key, iv, data, aad) => {
    const cipher = createCipheriv('aes-256-gcm', key, iv); cipher.setAAD(aad);
    return { data: Buffer.concat([cipher.update(data), cipher.final()]), tag: cipher.getAuthTag() };
  },
};
const book = createDemoBook('2026-10', '2026-10-25');
const envelope = await encryptBook(book, password, crypto);
const hash = createHash('sha256').update(JSON.stringify(book)).digest('hex');
const devicePayload = JSON.stringify({ synthetic: true });
const deviceEnvelope = await encryptEnvelope(devicePayload, 'device-key', password, crypto);
const deviceHash = createHash('sha256').update(devicePayload).digest('hex');
const altered = field => { const item = JSON.parse(envelope); item[field] = (item[field][0] === 'a' ? 'b' : 'a') + item[field].slice(1); return JSON.stringify(item); };
const change = fields => JSON.stringify({ ...JSON.parse(envelope), ...fields });
const cases = [
  { envelope, password, purpose: 'backup', expected: hash },
  { envelope, password: wrong, purpose: 'backup', expected: 'rejected' },
  { envelope: deviceEnvelope, password, purpose: 'device-key', expected: deviceHash },
  { envelope: deviceEnvelope, password, purpose: 'backup', expected: 'rejected' },
  ...['ciphertext', 'tag', 'salt', 'iv'].map(field => ({ envelope: altered(field), password, purpose: 'backup', expected: 'rejected' })),
  ...[{ version: 2 }, { kdf: 'attacker-selected-cost' }, { purpose: 'device-key' }, { algorithm: 'AES-CBC' }, { extra: true }].map(fields => ({ envelope: change(fields), password, purpose: 'backup', expected: 'rejected' })),
  { envelope: envelope.slice(0, -8), password, purpose: 'backup', expected: 'rejected' },
  { envelope: envelope.replace('"format":', '"format":"myfinance","format":'), password, purpose: 'backup', expected: 'rejected' },
];
assert.ok(process.env.MYFINANCE_PROOF_CLASSPATH, 'Set MYFINANCE_PROOF_CLASSPATH to the proof jar and dependencies');
const child = spawn('java', ['-cp', process.env.MYFINANCE_PROOF_CLASSPATH, 'br.com.myfinance.compatibility.EnvelopeProofKt'], { stdio: ['pipe', 'pipe', 'pipe'] });
let stdout = ''; let stderr = '';
child.stdout.setEncoding('utf8').on('data', chunk => { stdout += chunk; });
child.stderr.setEncoding('utf8').on('data', chunk => { stderr += chunk; });
child.stdin.end(cases.map(({ envelope: data, password: secret, purpose }) => JSON.stringify({ envelope: data, password: secret, purpose })).join('\n') + '\n');
const code = await new Promise((resolve, reject) => { child.on('error', reject); child.on('close', resolve); });
assert.equal(code, 0, `Kotlin proof failed: ${stderr}`);
assert.deepEqual(stdout.trim().split('\n'), cases.map(test => test.expected));
console.log(`${cases.length} legacy-envelope interoperability cases passed`);
