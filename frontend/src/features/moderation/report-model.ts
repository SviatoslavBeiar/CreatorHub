export const reportTargets = {
  USER: 'Profile',
  CREATOR: 'Creator page',
  POST: 'Post',
  COMMENT: 'Comment',
} as const;

export const reportCategories = {
  SPAM: 'Spam',
  HARASSMENT: 'Harassment',
  INAPPROPRIATE_CONTENT: 'Inappropriate content',
  FRAUD: 'Fraud',
  IMPERSONATION: 'Impersonation',
  COPYRIGHT: 'Copyright',
  OTHER: 'Other',
} as const;

export const caseStatuses = {
  OPEN: 'Open',
  IN_REVIEW: 'In review',
  RESOLVED: 'Resolved',
  DISMISSED: 'Dismissed',
} as const;

export type ReportTarget = keyof typeof reportTargets;
export type ReportCategory = keyof typeof reportCategories;
export type CaseStatus = keyof typeof caseStatuses;
export type ReportResource =
  | { targetType: 'USER'; targetUsername: string }
  | { targetType: Exclude<ReportTarget, 'USER'>; targetId: string };

export function isReportTarget(value: unknown): value is ReportTarget {
  return typeof value === 'string' && Object.hasOwn(reportTargets, value);
}

export function isReportCategory(value: unknown): value is ReportCategory {
  return typeof value === 'string' && Object.hasOwn(reportCategories, value);
}

export function isCaseStatus(value: unknown): value is CaseStatus {
  return typeof value === 'string' && Object.hasOwn(caseStatuses, value);
}

export const reportExplanationLimit = 1000;
