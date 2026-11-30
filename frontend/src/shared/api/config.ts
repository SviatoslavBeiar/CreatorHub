const configuredTimeout = Number(import.meta.env.VITE_API_TIMEOUT_MS);

export const apiConfig = {
  basePath: '/api',
  timeoutMs:
    Number.isInteger(configuredTimeout) &&
    configuredTimeout > 0 &&
    configuredTimeout <= 2_147_483_647
      ? configuredTimeout
      : 5_000,
} as const;
