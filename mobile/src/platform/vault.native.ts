import * as SecureStore from 'expo-secure-store';
import * as SQLite from 'expo-sqlite';
import * as DocumentPicker from 'expo-document-picker';
import * as Sharing from 'expo-sharing';
import { File, Paths } from 'expo-file-system';
import { FinanceStore } from '../application/financeStore';
import { categoriesWithDefaults, type FinanceBook } from '../domain/book';
import { validateBook } from '../domain/bookCommands';
import { monthAtOffset, monthOf } from '../domain/movements';
import { deviceToday } from './deviceDate';
import { assertBookAmounts, bookTimeZone } from '../domain/bookSelectors';
import { openCipherRepository } from '../persistence/bookRepository';
import { decryptBook, decryptEnvelope, encryptBook, encryptEnvelope, fromHex, MAX_ENVELOPE_CHARACTERS, toHex } from '../security/envelope';
import { nativeCrypto } from './nativeCrypto';
import { loadOrRecoverInitialBook, stageInitialBook, type PendingBookStorage } from './pendingBook';
import type { VaultSession } from './vaultTypes';

const PROFILE = 'myfinance.profile.v1';
const BIOMETRIC = 'myfinance.biometric.v1';
const STORE_OPTIONS = { keychainAccessible: SecureStore.WHEN_UNLOCKED_THIS_DEVICE_ONLY };
interface Material { key: string; username: string; openingMonth: FinanceBook['openingMonth'] }

function parseMaterial(payload: string): Material {
  const material = JSON.parse(payload) as Material;
  if (!material || !/^[0-9a-f]{64}$/.test(material.key) || typeof material.username !== 'string' || !material.username.trim()) throw new Error('Material protegido inválido.');
  monthAtOffset(material.openingMonth, 0);
  return material;
}

function pendingInitialBookStorage(): PendingBookStorage {
  const file = new File(Paths.document, 'myfinance-initial-book.pending.mfb');
  return {
    get exists() { return file.exists; },
    read: () => file.text(),
    write: (contents) => file.write(contents),
    delete: () => { if (file.exists) file.delete(); },
  };
}

function verifyCipherBeforeProfileWrite(key: Uint8Array): void {
  const name = `myfinance-capability-${toHex(nativeCrypto.randomBytes(8))}.db`;
  let repository: ReturnType<typeof openCipherRepository> | null = null;
  try {
    repository = openCipherRepository(() => SQLite.openDatabaseSync(name, { useNewConnection: true }), key);
  } finally {
    try { repository?.close(); }
    finally { try { SQLite.deleteDatabaseSync(name); } catch { /* The probe contains no financial data. */ } }
  }
}

async function openSession(material: Material): Promise<VaultSession> {
  const keyHex = material.key;
  const key = fromHex(keyHex);
  const username = material.username;
  const openingMonth = material.openingMonth;
  material.key = '';
  let repository: ReturnType<typeof openCipherRepository>;
  try { repository = openCipherRepository(() => SQLite.openDatabaseSync('myfinance-local-v1.db', { useNewConnection: true }), key); }
  catch (error) { key.fill(0); throw error; }
  let live = true;
  const assertLive = () => { if (!live) throw new Error('A sessão foi bloqueada.'); };
  let book: FinanceBook;
  try {
    book = await loadOrRecoverInitialBook(repository, pendingInitialBookStorage(), keyHex, nativeCrypto);
    // The book's opening month may change after retroactive entries or a validated restore.
    // The original profile month is metadata, not an integrity check for the encrypted book.
    if (book.openingMonth > monthOf(deviceToday(bookTimeZone(book)))) throw new Error('A abertura desse livro está no futuro. Confira a data do aparelho.');
    assertBookAmounts(book, deviceToday(bookTimeZone(book)));
  } catch (error) { repository.close(); key.fill(0); throw error; }
  const store = new FinanceStore(book, (next, revision, previous) => { assertLive(); repository.commit(next, previous, revision); });
  return {
    username, store,
    lock: () => { if (live) { live = false; try { repository.close(); } finally { key.fill(0); } } },
    enableBiometrics: async () => {
      assertLive();
      if (!SecureStore.canUseBiometricAuthentication()) {
        throw new Error('Configure uma biometria no aparelho para ativar o desbloqueio.');
      }
      await SecureStore.setItemAsync(BIOMETRIC, JSON.stringify({ key: toHex(key), username, openingMonth }),
        { ...STORE_OPTIONS, requireAuthentication: true, authenticationPrompt: 'Confirmar biometria para ativar o desbloqueio' });
      assertLive();
    },
    changePassword: async (current, next) => {
      assertLive();
      const wrapped = await SecureStore.getItemAsync(PROFILE, STORE_OPTIONS);
      if (!wrapped) throw new Error('Perfil indisponível.');
      const verified = parseMaterial(await decryptEnvelope(wrapped, 'device-key', current, nativeCrypto));
      if (verified.key !== toHex(key)) throw new Error('Perfil incompatível com a sessão.');
      const replacement = await encryptEnvelope(JSON.stringify(verified), 'device-key', next, nativeCrypto);
      assertLive(); await SecureStore.setItemAsync(PROFILE, replacement, STORE_OPTIONS);
    },
    exportBackup: async (password) => {
      assertLive();
      const encrypted = await encryptBook(store.snapshot(), password, nativeCrypto);
      assertLive();
      if (!await Sharing.isAvailableAsync()) throw new Error('Compartilhamento indisponível.');
      const file = new File(Paths.cache, `myfinance-${Date.now()}.mfb`);
      file.write(encrypted);
      try { await Sharing.shareAsync(file.uri, { mimeType: 'application/octet-stream', dialogTitle: 'Salvar backup cifrado' }); }
      finally { if (file.exists) file.delete(); }
    },
    readBackup: async (password) => {
      assertLive();
      return readBackupFile(password);
    },
    restore: (candidate) => {
      const restored = { ...candidate, categories: categoriesWithDefaults(candidate.categories) };
      if (restored.openingMonth > monthOf(deviceToday(bookTimeZone(restored)))) throw new Error('A abertura do backup está no futuro.');
      assertBookAmounts(restored, deviceToday(bookTimeZone(restored)));
      assertLive(); repository.save(restored, store.snapshot().audit.length);
      // The host remounts the finance UI from the repository after a confirmed restore.
    },
  };
}

export async function hasVault(): Promise<boolean> { return await SecureStore.getItemAsync(PROFILE, STORE_OPTIONS) !== null; }

export async function createVault(username: string, password: string, book: FinanceBook): Promise<VaultSession> {
  if (!username.trim()) throw new Error('Informe seu nome.');
  if (await hasVault()) throw new Error('Já existe um perfil local. Desbloqueie ou restaure um backup.');
  if (book.openingMonth > monthOf(deviceToday(bookTimeZone(book)))) throw new Error('A abertura do livro não pode estar no futuro.');
  validateBook(book);
  assertBookAmounts(book, deviceToday(bookTimeZone(book)));
  const key = nativeCrypto.randomBytes(32);
  const material = { key: toHex(key), username: username.trim(), openingMonth: book.openingMonth };
  const pending = pendingInitialBookStorage();
  let repository: ReturnType<typeof openCipherRepository> | null = null;
  try {
    // Probe a temporary database first; a crash before profile persistence must not orphan the real database.
    verifyCipherBeforeProfileWrite(key);
    await stageInitialBook(book, material.key, pending, nativeCrypto);
    const wrapped = await encryptEnvelope(JSON.stringify(material), 'device-key', password, nativeCrypto);
    await SecureStore.deleteItemAsync(BIOMETRIC, STORE_OPTIONS);
    await SecureStore.setItemAsync(PROFILE, wrapped, STORE_OPTIONS);
    // The encrypted pending copy survives a crash/failure until the book transaction commits.
    repository = openCipherRepository(() => SQLite.openDatabaseSync('myfinance-local-v1.db', { useNewConnection: true }), key);
    repository.save(book, null);
  } finally { repository?.close(); key.fill(0); }
  return openSession(material);
}

export async function unlockVault(password: string): Promise<VaultSession> {
  const wrapped = await SecureStore.getItemAsync(PROFILE, STORE_OPTIONS);
  if (!wrapped) throw new Error('Nenhum perfil local foi encontrado.');
  return openSession(parseMaterial(await decryptEnvelope(wrapped, 'device-key', password, nativeCrypto)));
}

export async function unlockWithBiometrics(): Promise<VaultSession> {
  let protectedMaterial: string | null;
  try {
    protectedMaterial = await SecureStore.getItemAsync(BIOMETRIC,
      { ...STORE_OPTIONS, requireAuthentication: true, authenticationPrompt: 'Desbloquear registros locais' });
  } catch {
    throw new Error('Não foi possível concluir a autenticação biométrica. Tente novamente ou use sua senha local.');
  }
  if (!protectedMaterial) throw new Error('A biometria não está ativada ou precisa ser reativada. Use sua senha local.');
  try {
    return await openSession(parseMaterial(protectedMaterial));
  } catch {
    throw new Error('A autenticação foi concluída, mas não foi possível abrir o cofre. Tente com sua senha local.');
  }
}

/** Recovery uses only the backup password. The device session must be reauthenticated before replacement. */
export async function readBackupFile(password: string): Promise<FinanceBook | null> {
  const selected = await DocumentPicker.getDocumentAsync({ type: '*/*', copyToCacheDirectory: true, multiple: false });
  if (selected.canceled) return null;
  const file = new File(selected.assets[0].uri);
  try {
    if (file.size > MAX_ENVELOPE_CHARACTERS) throw new Error('Arquivo acima do limite permitido.');
    return await decryptBook(await file.text(), password, nativeCrypto);
  } finally { if (file.exists) file.delete(); }
}
