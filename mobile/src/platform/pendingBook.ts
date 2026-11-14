import type { FinanceBook } from '../domain/book.ts';
import { validateBook } from '../domain/bookCommands.ts';
import type { BookRepository } from '../persistence/bookRepository.ts';
import { decryptBook, encryptBook, type CryptoProvider } from '../security/envelope.ts';

export interface PendingBookStorage {
  readonly exists: boolean;
  read(): Promise<string>;
  write(contents: string): void;
  delete(): void;
}

type InitialBookRepository = Pick<BookRepository, 'load' | 'save'>;

/** Stage an authenticated, encrypted copy before publishing a new profile key. */
export async function stageInitialBook(book: FinanceBook, key: string, storage: PendingBookStorage, crypto: CryptoProvider): Promise<void> {
  validateBook(book);
  storage.write(await encryptBook(book, key, crypto));
}

function removePendingCopy(storage: PendingBookStorage): void {
  if (!storage.exists) return;
  try { storage.delete(); }
  catch { /* This is still ciphertext; retry cleanup after the committed book opens next time. */ }
}

/** Recover a profile creation interrupted between saving its key and committing its first book. */
export async function loadOrRecoverInitialBook(
  repository: InitialBookRepository,
  storage: PendingBookStorage,
  key: string,
  crypto: CryptoProvider,
): Promise<FinanceBook> {
  const loaded = repository.load();
  if (loaded) {
    removePendingCopy(storage);
    return loaded;
  }
  if (!storage.exists) throw new Error('O cofre não contém o livro inicial nem uma cópia pendente; nenhum saldo vazio será inventado. Restaure um backup ou revise o perfil antes de continuar.');

  const recovered = await decryptBook(await storage.read(), key, crypto);
  repository.save(recovered, null);
  const committed = repository.load();
  if (!committed || JSON.stringify(committed) !== JSON.stringify(recovered)) throw new Error('A recuperação do livro inicial não foi confirmada.');
  removePendingCopy(storage);
  return committed;
}
