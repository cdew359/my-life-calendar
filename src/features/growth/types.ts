export interface GrowthConfig {
  server: string;
  token: string;
  username?: string;
}
export type ResultStatus =
  "UNKNOWN" | "SUCCEEDED" | "SOLD_OUT" | "INSUFFICIENT_BALANCE" | "UNAVAILABLE" | "PRODUCT_CHANGED";
export interface Overview {
  balance: string;
  walletVersion: string;
  walletInitialized: boolean;
  walletUpdatedAt: number | null;
  unlockedAchievementCount: string;
}
export interface Pool {
  available: string;
  totalIssued: string;
  totalClaimed: string;
  issuedThrough: string | null;
  nextReleaseAt: number;
  issuanceCaughtUp: boolean;
  observedAt: number;
}
export interface Product {
  code: string;
  name: string;
  description: string;
  iconKey: string;
  price: string;
  definitionVersion: string;
  remainingStock: string;
  soldOut: boolean;
}
export interface Display {
  badgeCode: string | null;
  version: string;
}
export interface OwnedBadge {
  badgeCode: string;
  name: string;
  iconKey: string;
  acquiredAt: number;
}
export interface Page<T> {
  items: T[];
  hasMore: boolean;
  nextAfterCode: string | null;
}
export interface Mine extends Page<OwnedBadge> {
  display: Display;
}
export interface PurchaseResult {
  orderId: string;
  badgeCode: string;
  name: string;
  iconKey: string;
  price: string;
  definitionVersion: string;
  chargedCoins: string;
  transactionId: string | null;
  balanceAfter: string | null;
  walletVersion: string | null;
  completedAt: number;
}
export interface PurchaseReceipt {
  requestId: string;
  status: ResultStatus;
  result: PurchaseResult | null;
  replayed: boolean;
}
export interface ClaimReceipt {
  requestId: string;
  status: "UNKNOWN" | "SUCCEEDED" | "SOLD_OUT";
  amount: string | null;
  transactionId: string | null;
  balanceAfter: string | null;
  walletVersion: string | null;
  completedAt: number | null;
}
export interface Progress {
  completedPlanCount: number;
  diaryEntryCount: number;
  calendarObservedAt: number;
  diaryObservedAt: number;
}
export interface Definition {
  code: string;
  name: string;
  description: string;
  metricType: "PLAN_COMPLETED_COUNT" | "DIARY_ENTRY_COUNT";
  targetValue: number;
  level: "SMALL" | "LARGE";
  rewardCoins: number;
  version: number;
}
export interface Unlocked {
  code: string;
  name: string;
  definitionVersion: number;
  metricType: Definition["metricType"];
  targetValue: number;
  metricValue: number;
  level: Definition["level"];
  rewardCoins: number;
  unlockedAt: number;
}
export interface Achievements {
  progress: Progress;
  definitions: Definition[];
  unlocked: Unlocked[];
}
export interface RefreshResult {
  awardedCoins: string;
  complete: boolean;
  pendingCodes: string[];
}
export interface CoinTransaction {
  id: string;
  sourceType: "ACHIEVEMENT" | "POOL_CLAIM" | "SHOP_PURCHASE";
  delta: string;
  balanceAfter: string;
  walletVersion: string;
  createdAt: number;
}
export interface Transactions {
  items: CoinTransaction[];
  hasMore: boolean;
  nextBeforeVersion: string | null;
}
export type PendingOperation =
  | { kind: "claim"; requestId: string; createdAt: number }
  | {
      kind: "purchase";
      requestId: string;
      createdAt: number;
      badgeCode: string;
      expectedDefinitionVersion: string;
    };
