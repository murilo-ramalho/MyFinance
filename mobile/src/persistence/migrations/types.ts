export type SqlValue = string | number | null;

export interface BookDatabase {
  execSync(sql: string): void;
  runSync(sql: string, ...parameters: SqlValue[]): unknown;
  getAllSync<T>(sql: string, ...parameters: SqlValue[]): T[];
  getFirstSync<T>(sql: string, ...parameters: SqlValue[]): T | null;
  closeSync(): void;
}

export interface SchemaMigration {
  readonly version: number;
  readonly apply: (database: BookDatabase) => void;
}
