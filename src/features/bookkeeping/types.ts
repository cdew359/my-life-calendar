export type TransactionScope = "FAMILY" | "PERSONAL";
export type ScopeFilter = TransactionScope | "UNCLASSIFIED";
export type TransactionType = "INCOME" | "EXPENSE";
export interface BookkeepingConfig {
  server: string;
  token: string;
  username?: string;
}
export interface Category {
  id: string;
  type: TransactionType;
  name: string;
  code: string;
  sortOrder: number;
}
export interface Ledger {
  ledger: { id: string; name: string; currency: "CNY" };
  categories: Category[];
}
export interface Transaction {
  /** 历史未分类记录为 null。 */
  scope: TransactionScope | null;
  id: string;
  type: TransactionType;
  amount: string;
  categoryId: string;
  occurredOn: string;
  remark: string;
  version: number;
  createdAt: number;
  updatedAt: number;
  deletedAt: number | null;
}
export interface TransactionInput {
  scope: TransactionScope | "";
  type: TransactionType;
  amount: string;
  categoryId: string;
  occurredOn: string;
  remark: string;
}
export interface CreateInput extends TransactionInput {
  clientRequestId: string;
}
export interface UpdateInput extends TransactionInput {
  expectedVersion: number;
}
export interface TransactionPage {
  items: Transaction[];
  total: number;
  page: number;
  pageSize: number;
}
export interface MonthlyStatistics {
  month: string;
  currency: "CNY";
  income: string;
  expense: string;
  net: string;
  incomeCount: number;
  expenseCount: number;
  expenseByCategory: {
    categoryId: string;
    name: string;
    amount: string;
    count: number;
    percentage: string;
  }[];
}
export interface DailyStatistics {
  date: string;
  currency: "CNY";
  income: string;
  expense: string;
  incomeCount: number;
  expenseCount: number;
}
export interface ListFilter {
  scope?: ScopeFilter;
  month: string;
  type?: TransactionType;
  categoryId?: string;
  page: number;
  pageSize?: number;
}
