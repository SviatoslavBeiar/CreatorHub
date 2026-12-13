const { readFileSync } = require('node:fs');
const { chromium } = require('../../e2e/node_modules/@playwright/test');

const origin = new URL(
  process.env.CREATORHUB_PERF_URL ?? 'http://127.0.0.1:3500',
);
const samples = Number(process.env.CREATORHUB_PERF_BROWSER_SAMPLES ?? 5);
const fixture = process.env.CREATORHUB_PERF_BROWSER_FIXTURE
  ? JSON.parse(
      readFileSync(process.env.CREATORHUB_PERF_BROWSER_FIXTURE, 'utf8'),
    )
  : {};

if (
  origin.protocol !== 'http:' ||
  origin.hostname !== '127.0.0.1' ||
  !origin.port ||
  ['3000', '8080'].includes(origin.port) ||
  origin.href !== `${origin.origin}/`
) {
  throw new Error(
    'Use the HTTP loopback origin of an isolated benchmark stack.',
  );
}
if (!Number.isInteger(samples) || samples < 1 || samples > 10) {
  throw new Error('Choose between one and ten samples per route.');
}

const profiles = [
  { name: 'desktop', width: 1440, height: 900, scale: 1, mobile: false },
  { name: 'mobile', width: 390, height: 844, scale: 2, mobile: true },
];
const profileFilter = process.env.CREATORHUB_PERF_BROWSER_PROFILE;
const selectedProfiles = profileFilter
  ? profiles.filter((profile) => profile.name === profileFilter)
  : profiles;
if (!selectedProfiles.length) throw new Error('Choose desktop or mobile.');

const routes = [
  { name: 'landing', path: '/', ready: '.hero-art img' },
  {
    name: 'discovery',
    path: '/discover/creators',
    ready: '[aria-label="Creator results"]',
  },
];

if (fixture.creatorSlug && fixture.creatorName) {
  const creatorPath = `/c/${encodeURIComponent(fixture.creatorSlug)}`;
  routes.push({
    name: 'storefront',
    path: creatorPath,
    heading: fixture.creatorName,
  });
  if (fixture.postSlug && fixture.postTitle) {
    routes.push({
      name: 'post',
      path: `${creatorPath}/posts/${encodeURIComponent(fixture.postSlug)}`,
      heading: fixture.postTitle,
    });
  }
}

if (fixture.email && fixture.password) {
  routes.push(
    {
      name: 'feed',
      path: '/feed',
      heading: 'Following feed',
      authenticated: true,
    },
    {
      name: 'studio',
      path: '/studio',
      heading: 'Creator Studio',
      authenticated: true,
    },
    {
      name: 'analytics',
      path: '/studio/analytics',
      ready: '.analytics-period',
      authenticated: true,
    },
    {
      name: 'notifications',
      path: '/notifications',
      heading: 'Notifications',
      authenticated: true,
    },
  );
}

const routeFilter = process.env.CREATORHUB_PERF_BROWSER_ROUTES?.split(',');
const selectedRoutes = routeFilter
  ? routes.filter((route) => routeFilter.includes(route.name))
  : routes;
if (
  routeFilter?.some(
    (name) => !selectedRoutes.some((route) => route.name === name),
  )
) {
  throw new Error(
    'Choose a comma-separated list of routes available with the browser fixture.',
  );
}

async function authenticate(browser) {
  const context = await browser.newContext({ baseURL: origin.origin });
  try {
    const csrf = await context.request.get('/api/v1/auth/csrf');
    if (!csrf.ok())
      throw new Error(`Synthetic CSRF request returned ${csrf.status()}.`);
    const { token } = await csrf.json();
    const login = await context.request.post('/api/v1/auth/login', {
      headers: { Origin: origin.origin, 'X-XSRF-TOKEN': token },
      data: { email: fixture.email, password: fixture.password },
    });
    if (!login.ok())
      throw new Error(`Synthetic sign-in returned ${login.status()}.`);
    return await context.storageState();
  } finally {
    await context.close();
  }
}

async function measure(browser, route, profile, session) {
  const context = await browser.newContext({
    baseURL: origin.origin,
    viewport: { width: profile.width, height: profile.height },
    deviceScaleFactor: profile.scale,
    isMobile: profile.mobile,
    hasTouch: profile.mobile,
    serviceWorkers: 'block',
    storageState: route.authenticated ? session.storageState : undefined,
  });
  try {
    const page = await context.newPage();
    let pageErrors = 0;
    let apiRequests = 0;
    let unexpectedApiResponses = 0;
    page.on('pageerror', () => {
      pageErrors += 1;
    });
    page.on('response', (response) => {
      const { pathname } = new URL(response.url());
      if (!pathname.startsWith('/api/')) return;
      apiRequests += 1;
      const expectedGuestRefresh =
        !route.authenticated &&
        pathname === '/api/v1/auth/refresh' &&
        response.status() === 401;
      if (response.status() >= 400 && !expectedGuestRefresh)
        unexpectedApiResponses += 1;
    });
    await page.addInitScript(() => {
      window.benchmarkLcp = null;
      new PerformanceObserver((list) => {
        const lcp = list.getEntries().at(-1);
        if (lcp)
          window.benchmarkLcp = {
            ms: lcp.startTime,
            tag: lcp.element?.tagName ?? null,
          };
      }).observe({ type: 'largest-contentful-paint', buffered: true });

      if (PerformanceObserver.supportedEntryTypes.includes('layout-shift')) {
        window.benchmarkCls = 0;
        let sessionStart = 0;
        let previousShift = 0;
        let sessionValue = 0;
        new PerformanceObserver((list) => {
          for (const shift of list.getEntries()) {
            if (shift.hadRecentInput) continue;
            if (
              !sessionValue ||
              shift.startTime - previousShift >= 1000 ||
              shift.startTime - sessionStart >= 5000
            ) {
              sessionStart = shift.startTime;
              sessionValue = 0;
            }
            previousShift = shift.startTime;
            sessionValue += shift.value;
            window.benchmarkCls = Math.max(window.benchmarkCls, sessionValue);
          }
        }).observe({ type: 'layout-shift', buffered: true });
      }
    });
    if (profile.mobile) {
      const cdp = await context.newCDPSession(page);
      await cdp.send('Emulation.setCPUThrottlingRate', { rate: 4 });
      await cdp.send('Network.enable');
      await cdp.send('Network.emulateNetworkConditions', {
        offline: false,
        latency: 80,
        downloadThroughput: 200_000,
        uploadThroughput: 93_750,
      });
    }

    const response = await page.goto(route.path, {
      waitUntil: 'domcontentloaded',
      timeout: 20_000,
    });
    if (!response?.ok())
      throw new Error(`${route.name} document returned ${response?.status()}.`);
    const ready = route.heading
      ? page.getByRole('heading', { name: route.heading, exact: true })
      : page.locator(route.ready);
    await ready.waitFor({ state: 'visible', timeout: 15_000 });
    const readyMs = await page.evaluate(() => performance.now());
    await page.waitForLoadState('networkidle', { timeout: 15_000 });

    const timing = await page.evaluate(() => {
      const metrics = performance.getEntriesByType('navigation')[0];
      const resources = performance.getEntriesByType('resource');
      const scripts = resources.filter((entry) =>
        new URL(entry.name).pathname.endsWith('.js'),
      );
      return {
        domContentLoadedMs: metrics.domContentLoadedEventEnd,
        loadMs: metrics.loadEventEnd,
        lcpMs: window.benchmarkLcp?.ms ?? null,
        lcpElement: window.benchmarkLcp?.tag ?? null,
        cls: window.benchmarkCls ?? null,
        jsRequests: scripts.length,
        jsDecodedBytes: scripts.reduce(
          (total, entry) => total + entry.decodedBodySize,
          0,
        ),
        jsEncodedBytes: scripts.reduce(
          (total, entry) => total + entry.encodedBodySize,
          0,
        ),
        totalTransferBytes:
          metrics.transferSize +
          resources.reduce((total, entry) => total + entry.transferSize, 0),
      };
    });
    if (
      timing.lcpMs === null ||
      timing.jsRequests === 0 ||
      pageErrors ||
      unexpectedApiResponses
    ) {
      throw new Error(
        `${route.name} did not render cleanly (${JSON.stringify({ ...timing, pageErrors, unexpectedApiResponses })}).`,
      );
    }
    // Keep the rotated cookie in memory for the next cold browser context.
    if (route.authenticated)
      session.storageState = await context.storageState();
    return {
      ...timing,
      readyMs,
      apiRequests,
      pageErrors,
      unexpectedApiResponses,
    };
  } finally {
    await context.close();
  }
}

async function main() {
  const browser = await chromium.launch({
    channel: process.env.PLAYWRIGHT_CHANNEL ?? 'chrome',
  });
  const chrome = browser.version();
  const results = [];
  try {
    const session = {
      storageState: selectedRoutes.some((route) => route.authenticated)
        ? await authenticate(browser)
        : undefined,
    };
    for (const profile of selectedProfiles) {
      for (const route of selectedRoutes) {
        console.error(`Measuring ${profile.name} ${route.name}`);
        // The first browser context warms the application while each recorded navigation stays cache-cold.
        await measure(browser, route, profile, session);
        for (let run = 1; run <= samples; run += 1) {
          results.push({
            profile: profile.name,
            route: route.name,
            run,
            ...(await measure(browser, route, profile, session)),
          });
        }
      }
    }
  } finally {
    console.log(
      JSON.stringify(
        { chrome, samples, profiles: selectedProfiles, results },
        null,
        2,
      ),
    );
    await browser.close();
  }
}

main().catch((error) => {
  console.error(error.message);
  process.exitCode = 1;
});
