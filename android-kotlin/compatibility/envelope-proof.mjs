import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createCipheriv, createDecipheriv, createHash, randomBytes, scrypt } from 'node:crypto';
import { decryptEnvelope, encryptBook, encryptEnvelope, SCRYPT_PROFILE } from '../../mobile/src/security/envelope.ts';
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
  open: (key, iv, data, aad, tag) => {
    const decipher = createDecipheriv('aes-256-gcm', key, iv); decipher.setAAD(aad); decipher.setAuthTag(tag);
    return Buffer.concat([decipher.update(data), decipher.final()]);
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
  { mode: 'open', envelope, password, purpose: 'backup', expected: hash },
  { mode: 'open', envelope, password: wrong, purpose: 'backup', expected: 'rejected' },
  { mode: 'open', envelope: deviceEnvelope, password, purpose: 'device-key', expected: deviceHash },
  { mode: 'open', envelope: deviceEnvelope, password, purpose: 'backup', expected: 'rejected' },
  ...['ciphertext', 'tag', 'salt', 'iv'].map(field => ({ mode: 'open', envelope: altered(field), password, purpose: 'backup', expected: 'rejected' })),
  ...[{ version: 2 }, { kdf: 'attacker-selected-cost' }, { purpose: 'device-key' }, { algorithm: 'AES-CBC' }, { extra: true }].map(fields => ({ mode: 'open', envelope: change(fields), password, purpose: 'backup', expected: 'rejected' })),
  { mode: 'open', envelope: envelope.slice(0, -8), password, purpose: 'backup', expected: 'rejected' },
  { mode: 'open', envelope: envelope.replace('"format":', '"format":"myfinance","format":'), password, purpose: 'backup', expected: 'rejected' },
];
const kotlinSealCases = [
  { mode: 'seal', plaintext: JSON.stringify(book), password, purpose: 'backup' },
  { mode: 'seal', plaintext: devicePayload, password, purpose: 'device-key' },
];
assert.ok(process.env.MYFINANCE_PROOF_CLASSPATH, 'Set MYFINANCE_PROOF_CLASSPATH to the proof jar and dependencies');
const child = spawn('java', ['-cp', process.env.MYFINANCE_PROOF_CLASSPATH, 'br.com.myfinance.compatibility.EnvelopeProofKt'], { stdio: ['pipe', 'pipe', 'pipe'] });
let stdout = ''; let stderr = '';
child.stdout.setEncoding('utf8').on('data', chunk => { stdout += chunk; });
child.stderr.setEncoding('utf8').on('data', chunk => { stderr += chunk; });
child.stdin.end([...cases, ...kotlinSealCases].map(({ mode, envelope: data, plaintext, password: secret, purpose }) => JSON.stringify({ mode, envelope: data, plaintext, password: secret, purpose })).join('\n') + '\n');
const code = await new Promise((resolve, reject) => { child.on('error', reject); child.on('close', resolve); });
assert.equal(code, 0, `Kotlin proof failed: ${stderr}`);
const results = stdout.trim().split('\n');
assert.deepEqual(results.slice(0, cases.length), cases.map(test => test.expected));
for (let index = 0; index < kotlinSealCases.length; index += 1) {
  const test = kotlinSealCases[index];
  const sealed = JSON.parse(results[cases.length + index]);
  const generated = JSON.parse(sealed.envelope);
  const header = { format: generated.format, version: generated.version, algorithm: generated.algorithm,
    purpose: generated.purpose, kdf: generated.kdf, salt: generated.salt, iv: generated.iv };
  assert.equal(sealed.headerHash, createHash('sha256').update(JSON.stringify(header)).digest('hex'), `Kotlin AAD header mismatch for ${test.purpose}`);
  assert.equal(sealed.payloadHash, createHash('sha256').update(test.plaintext).digest('hex'), `Kotlin plaintext encoding mismatch for ${test.purpose}`);
  const derivedKey = await crypto.deriveKey(test.password, Buffer.from(generated.salt, 'hex'));
  try {
    assert.equal(sealed.keyHash, createHash('sha256').update(derivedKey).digest('hex'), `Kotlin KDF key mismatch for ${test.purpose}`);
    const cipher = createCipheriv('aes-256-gcm', derivedKey, Buffer.from(generated.iv, 'hex'));
    cipher.setAAD(Buffer.from(JSON.stringify(header)));
    const referenceCiphertext = Buffer.concat([cipher.update(Buffer.from(test.plaintext, 'utf8')), cipher.final()]);
    assert.equal(generated.ciphertext, referenceCiphertext.toString('hex'), `Kotlin AES-GCM ciphertext mismatch for ${test.purpose}`);
    assert.equal(generated.tag, cipher.getAuthTag().toString('hex'), `Kotlin AES-GCM tag mismatch for ${test.purpose}`);
    const directlyOpened = crypto.open(derivedKey, Buffer.from(generated.iv, 'hex'), Buffer.from(generated.ciphertext, 'hex'),
      Buffer.from(JSON.stringify(header)), Buffer.from(generated.tag, 'hex'));
    assert.equal(directlyOpened.toString('utf8'), test.plaintext, `Node AES-GCM direct open mismatch for ${test.purpose}`);
    directlyOpened.fill(0);
  } finally { derivedKey.fill(0); }
  const opened = await decryptEnvelope(sealed.envelope, test.purpose, test.password, crypto);
  assert.equal(opened, test.plaintext);
}
console.log(`${cases.length} Kotlin-open and ${kotlinSealCases.length} Kotlin-seal interoperability cases passed`);
