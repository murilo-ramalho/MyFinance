import * as SecureStore from 'expo-secure-store';
import { unlockWithBiometrics } from '../../src/platform/vault.native';

jest.mock('../../src/platform/nativeCrypto', () => ({ nativeCrypto: {} }));
jest.mock('expo-secure-store', () => ({
  WHEN_UNLOCKED_THIS_DEVICE_ONLY: 1,
  getItemAsync: jest.fn(),
}));

describe('native biometric unlock boundaries', () => {
  beforeEach(() => jest.clearAllMocks());

  test('a missing protected item never opens a session', async () => {
    jest.mocked(SecureStore.getItemAsync).mockResolvedValue(null);
    await expect(unlockWithBiometrics()).rejects.toThrow('A biometria não está ativada ou precisa ser reativada');
    expect(SecureStore.getItemAsync).toHaveBeenCalledWith(expect.any(String), expect.objectContaining({ requireAuthentication: true }));
  });

  test('authentication failure is reported without exposing provider details', async () => {
    jest.mocked(SecureStore.getItemAsync).mockRejectedValue(new Error('provider detail'));
    await expect(unlockWithBiometrics()).rejects.toThrow('Não foi possível concluir a autenticação biométrica');
  });

  test('invalid protected material is distinguished from authentication failure', async () => {
    jest.mocked(SecureStore.getItemAsync).mockResolvedValue('{}');
    await expect(unlockWithBiometrics()).rejects.toThrow('A autenticação foi concluída, mas não foi possível abrir o cofre');
  });
});
