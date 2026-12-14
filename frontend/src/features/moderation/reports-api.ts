import { writeWithCsrf } from '@/features/auth/auth-api';
import { requestJson } from '@/shared/api/http-client';
import {
  isInstant,
  isRecord,
  isUuid,
  readPage,
} from '@/shared/api/response-values';

import {
  isCaseStatus,
  isReportTarget,
  type CaseStatus,
  type ReportCategory,
  type ReportResource,
  type ReportTarget,
} from './report-model';

const root = '/v1/reports';
const resolutions = ['NO_ACTION', 'REVIEW_COMPLETED'] as const;

type NewReport = ReportResource & {
  category: ReportCategory;
  explanation?: string;
};

export type ReportReceipt = {
  id: string;
  targetType: ReportTarget;
  submittedAt: string;
  status: CaseStatus;
  resolution?: (typeof resolutions)[number];
};

function readReceipt(value: unknown): ReportReceipt {
  if (
    !isRecord(value) ||
    !isUuid(value.id) ||
    !isReportTarget(value.targetType) ||
    !isInstant(value.submittedAt) ||
    !isCaseStatus(value.status)
  ) {
    throw new Error('Unexpected report receipt.');
  }
  return {
    id: value.id,
    targetType: value.targetType,
    submittedAt: value.submittedAt,
    status: value.status,
    resolution: resolutions.find((item) => item === value.resolution),
  };
}

export async function submitReport(token: string, payload: NewReport) {
  return readReceipt(await writeWithCsrf(root, { token, payload }));
}

export async function myReports(
  token: string,
  page: number,
  signal: AbortSignal,
) {
  return readPage(
    await requestJson(`${root}?page=${page}`, {
      headers: { Authorization: `Bearer ${token}` },
      signal,
    }),
    readReceipt,
  );
}
