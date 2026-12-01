const { defineConfig } = require('@playwright/test');

module.exports = defineConfig({
  testDir: './tests',
  timeout: 90_000,
  workers: 1,
  use: {
    baseURL: process.env.CREATORHUB_E2E_URL ?? 'http://127.0.0.1:3300',
    channel: process.env.PLAYWRIGHT_CHANNEL,
  },
});
