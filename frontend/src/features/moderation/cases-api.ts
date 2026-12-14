import { writeWithCsrf } from '@/features/auth/auth-api';
import { requestJson } from '@/shared/api/http-client';
import {
  isCount,
  isInstant,
  isRecord,
  isUuid,
  readPage,
} from '@/shared/api/response-values';

import {
  isCaseStatus,
  isReportCategory,
  isReportTarget,
  type CaseStatus,
  type ReportCategory,
  type ReportTarget,
} from './report-model';

const root = '/v1/moderation/cases';
const actions = ['ASSIGN', 'RESOLVE', 'DISMISS', 'HIDE', 'RESTORE'] as const;
const events = [
  'ASSIGNED',
  'REVIEWED',
  'RESOLVED',
  'DISMISSED',
  'HIDDEN',
  'RESTORED',
] as const;

export type CaseAction = (typeof actions)[number];
export type CaseEventKind = (typeof events)[number];

export type CaseFilters = {
  page: number;
  status?: CaseStatus;
  targetType?: ReportTarget;
  category?: ReportCategory;
  from?: string;
  to?: string;
  query?: string;
};

export type CaseCommand =
  | { kind: 'ASSIGN'; assigneeId?: string }
  | { kind: Exclude<CaseAction, 'ASSIGN'>; reason: string };

function readCaseSummary(value: unknown) {
  if (
    !isRecord(value) ||
    !isUuid(value.id) ||
    !isReportTarget(value.targetType) ||
    !isUuid(value.targetId) ||
    !isCaseStatus(value.status) ||
    !isInstant(value.createdAt) ||
    !isCount(value.reportCount) ||
    typeof value.platformRestricted !== 'boolean'
  ) {
    throw new Error('Unexpected moderation case summary.');
  }
  return {
    id: value.id,
    targetType: value.targetType,
    targetId: value.targetId,
    ownerId: isUuid(value.ownerId) ? value.ownerId : undefined,
    assigneeId: isUuid(value.assigneeId) ? value.assigneeId : undefined,
    status: value.status,
    createdAt: value.createdAt,
    resolvedAt: isInstant(value.resolvedAt) ? value.resolvedAt : undefined,
    reportCount: value.reportCount,
    platformRestricted: value.platformRestricted,
  };
}

function readCaseReport(value: unknown) {
  if (
    !isRecord(value) ||
    !isUuid(value.id) ||
    !isUuid(value.reporterId) ||
    !isReportCategory(value.category) ||
    !isInstant(value.submittedAt)
  ) {
    throw new Error('Unexpected report in moderation case.');
  }
  return {
    id: value.id,
    reporterId: value.reporterId,
    category: value.category,
    submittedAt: value.submittedAt,
    explanation:
      typeof value.explanation === 'string' ? value.explanation : undefined,
  };
}

function readAction(value: unknown) {
  if (
    !isRecord(value) ||
    !isUuid(value.actorId) ||
    !isInstant(value.createdAt)
  ) {
    throw new Error('Unexpected moderation case event.');
  }
  const kind = events.find((item) => item === value.kind);
  if (!kind) throw new Error('Unexpected moderation case event.');
  return {
    kind,
    actorId: value.actorId,
    createdAt: value.createdAt,
    reason: typeof value.reason === 'string' ? value.reason : undefined,
    assigneeId: isUuid(value.assigneeId) ? value.assigneeId : undefined,
  };
}

function readDetail(value: unknown) {
  if (
    !isRecord(value) ||
    !Array.isArray(value.actions) ||
    !Array.isArray(value.allowedActions)
  ) {
    throw new Error('Unexpected moderation case response.');
  }
  const allowed: unknown[] = value.allowedActions;
  return {
    summary: readCaseSummary(value.summary),
    resolutionReason:
      typeof value.resolutionReason === 'string'
        ? value.resolutionReason
        : undefined,
    reports: readPage(value.reports, readCaseReport),
    actions: value.actions.map(readAction),
    actionsTruncated: value.actionsTruncated === true,
    allowedActions: actions.filter((action) => allowed.includes(action)),
  };
}

export type CaseDetail = ReturnType<typeof readDetail>;

function read(path: `/${string}`, token: string, signal: AbortSignal) {
  return requestJson(path, {
    headers: { Authorization: `Bearer ${token}` },
    signal,
  });
}

export async function listCases(
  token: string,
  filters: CaseFilters,
  signal: AbortSignal,
) {
  const params = new URLSearchParams();
  for (const [name, value] of Object.entries(filters)) {
    if (value !== undefined) params.set(name, String(value));
  }
  return readPage(
    await read(`${root}?${params}`, token, signal),
    readCaseSummary,
  );
}

export async function moderationCase(
  token: string,
  id: string,
  reportPage: number,
  signal: AbortSignal,
) {
  return readDetail(
    await read(
      `${root}/${encodeURIComponent(id)}?reportPage=${reportPage}`,
      token,
      signal,
    ),
  );
}

export async function updateCase(
  token: string,
  id: string,
  command: CaseCommand,
) {
  const path = `${root}/${encodeURIComponent(id)}` as const;
  if (command.kind === 'ASSIGN') {
    return readDetail(
      await writeWithCsrf(`${path}/assign`, {
        token,
        payload: { assigneeId: command.assigneeId },
      }),
    );
  }
  if (command.kind === 'RESOLVE' || command.kind === 'HIDE') {
    return readDetail(
      await writeWithCsrf(`${path}/resolve`, {
        token,
        payload: {
          reason: command.reason,
          action: command.kind === 'HIDE' ? 'HIDE' : 'NONE',
        },
      }),
    );
  }
  const endpoint = command.kind === 'DISMISS' ? 'dismiss' : 'restore';
  return readDetail(
    await writeWithCsrf(`${path}/${endpoint}`, {
      token,
      payload: { reason: command.reason },
    }),
  );
}
