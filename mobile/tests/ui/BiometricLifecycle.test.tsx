import { randomBytes } from 'node:crypto';
import { emptyBook } from '../../src/domain/book';
import { unlockVault, unlockWithBiometrics } from '../../src/platform/vault.native';

const mockGet = jest.fn();
const mockSet = jest.fn();
const mockOpenRepository = jest.fn();
const mockLoadBook = jest.fn();
const mockDecrypt = jest.fn();

jest.mock('expo-secure-store', () => ({
  WHEN_UNLOCKED_THIS_DEVICE_ONLY: 1,
  getItemAsync: (...args: unknown[]) => mockGet(...args),
  setItemAsync: (...args: unknown[]) => mockSet(...args),
  canUseBiometricAuthentication: () => true,
}));
jest.mock('expo-sqlite', () => ({ openDatabaseSync: jest.fn() }));
jest.mock('../../src/platform/nativeCrypto', () => ({ nativeCrypto: {} }));
jest.mock('../../src/platform/deviceDate', () => ({ deviceToday: () => '2026-10-25' }));
jest.mock('../../src/persistence/bookRepository', () => ({ openCipherRepository: (...args: unknown[]) => mockOpenRepository(...args) }));
jest.mock('../../src/platform/pendingBook', () => ({ loadOrRecoverInitialBook: (...args: unknown[]) => mockLoadBook(...args) }));
jest.mock('../../src/security/envelope', () => ({
  ...jest.requireActual('../../src/security/envelope'),
  decryptEnvelope: (...args: unknown[]) => mockDecrypt(...args),
}));

describe('biometric session lifecycle', () => {
  beforeEach(() => { jest.clearAllMocks(); });

  test('the authenticated copy retains the same key after the first session is locked', async () => {
    const runtimeKey = randomBytes(32);
    const material = JSON.stringify({ key: runtimeKey.toString('hex'), username: 'Perfil fictício', openingMonth: '2026-10' });
    let protectedCopy: string | null = null;
    const close = jest.fn();
    mockGet.mockImplementation(async (name: string) => name.includes('biometric') ? protectedCopy : 'profile-envelope');
    mockSet.mockImplementation(async (_name: string, value: string) => { protectedCopy = value; });
    mockDecrypt.mockResolvedValue(material);
    let saved = emptyBook('2026-10');
    mockLoadBook.mockImplementation(async () => saved);
    mockOpenRepository.mockImplementation((_open: unknown, key: Uint8Array) => {
      if (!Buffer.from(key).equals(runtimeKey)) throw new Error('Chave incorreta');
      return { close, commit: (book: typeof saved) => { saved = book; } };
    });

    const first = await unlockVault(randomBytes(24).toString('hex'));
    await first.enableBiometrics();
    first.store.save({ requestId: 'synthetic-retroactive', recordedAt: '2026-10-25T15:00:00.000Z', today: '2026-10-25', movement: {
      id: 'synthetic-movement', title: 'Movimento fictício', currency: 'BRL', direction: 'expense', moneyType: 'digital', amountMinor: 1234,
      nature: 'realized', cardId: null, projectId: null, occurredOn: '2026-09-10', expectedOn: null, plannedSettlementOn: null, settledOn: '2026-09-10',
    } });
    expect(saved.openingMonth).toBe('2026-09');
    first.lock();
    const passwordSession = await unlockVault(randomBytes(24).toString('hex'));
    expect(passwordSession.store.snapshot().movements).toHaveLength(1);
    passwordSession.lock();
    const reopened = await unlockWithBiometrics();
    expect(reopened.username).toBe('Perfil fictício');
    expect(mockOpenRepository).toHaveBeenCalledTimes(3);
    expect(mockSet).toHaveBeenCalledWith(expect.any(String), expect.any(String), expect.objectContaining({ requireAuthentication: true }));
    reopened.lock();
    expect(close).toHaveBeenCalledTimes(3);
    protectedCopy = JSON.stringify({ key: randomBytes(32).toString('hex'), username: 'Perfil fictício', openingMonth: '2026-10' });
    await expect(unlockWithBiometrics()).rejects.toThrow('não foi possível abrir o cofre');
    expect(close).toHaveBeenCalledTimes(3);
    runtimeKey.fill(0);
  });
  test('an opening month in the future is still rejected and the repository is closed', async () => {
    const runtimeKey = randomBytes(32);
    const material = JSON.stringify({ key: runtimeKey.toString('hex'), username: 'Perfil fictício', openingMonth: '2026-10' });
    const close = jest.fn();
    mockGet.mockResolvedValue('profile-envelope');
    mockDecrypt.mockResolvedValue(material);
    mockOpenRepository.mockReturnValue({ close });
    mockLoadBook.mockResolvedValue(emptyBook('2026-11'));
    await expect(unlockVault(randomBytes(24).toString('hex'))).rejects.toThrow('abertura desse livro está no futuro');
    expect(close).toHaveBeenCalledTimes(1);
    runtimeKey.fill(0);
  });

});
