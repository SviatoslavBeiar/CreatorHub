const { test, expect } = require('@playwright/test');
const { verifiedAccount, signIn } = require('../fixtures/account.cjs');

const viewports = [360, 390, 768, 1024, 1440];

async function expectNoPageOverflow(page) {
  await expect.poll(() => page.evaluate(() => (
    document.documentElement.scrollWidth - document.documentElement.clientWidth
  ))).toBeLessThanOrEqual(1);
}

async function textContrast(page) {
  return page.evaluate(() => {
    const root = getComputedStyle(document.documentElement);
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = 1;
    const context = canvas.getContext('2d', { willReadFrequently: true });
    if (!context) throw new Error('Canvas color measurement unavailable');

    const luminance = (token) => {
      const color = root.getPropertyValue(token).trim();
      if (!CSS.supports('color', color)) throw new Error(`Missing color ${token}`);
      context.clearRect(0, 0, 1, 1);
      context.fillStyle = color;
      context.fillRect(0, 0, 1, 1);
      const [red, green, blue, alpha] = context.getImageData(0, 0, 1, 1).data;
      if (alpha !== 255) throw new Error(`Expected opaque color ${token}`);
      const [r, g, b] = [red, green, blue].map((value) => {
        const channel = value / 255;
        return channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4;
      });
      return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    };

    return [
      ['--foreground', '--background'],
      ['--foreground', '--card'],
      ['--muted-foreground', '--background'],
      ['--muted-foreground', '--card'],
      ['--primary-foreground', '--primary'],
      ['--accent-foreground', '--accent-surface'],
      ['--success-foreground', '--success-surface'],
      ['--warning-foreground', '--warning-surface'],
      ['--danger-foreground', '--danger-surface'],
    ].map(([text, surface]) => {
      const values = [luminance(text), luminance(surface)];
      return { text, surface, ratio: (Math.max(...values) + 0.05) / (Math.min(...values) + 0.05) };
    });
  });
}

test('public layouts fit supported widths and retain readable light and dark states', async ({ page }) => {
  const errors = [];
  page.on('pageerror', (error) => errors.push(error.message));
  await page.emulateMedia({ colorScheme: 'light', reducedMotion: 'reduce' });
  for (const width of viewports) {
    await page.setViewportSize({ width, height: 900 });
    await page.goto('/');
    await expect(page.getByRole('main').getByRole('heading', { level: 1 })).toBeVisible();
    await expectNoPageOverflow(page);

    await page.goto('/login');
    await expect(page.getByRole('main').getByLabel('Email', { exact: true })).toBeVisible();
    await expect(page.getByRole('main').getByRole('button', { name: 'Sign in', exact: true })).toBeVisible();
    await expectNoPageOverflow(page);

    await page.goto('/discover/creators');
    await expect(page.getByRole('heading', { name: 'Discover creators' })).toBeVisible();
    await expect(page.getByRole('searchbox', { name: 'Search creators' })).toBeVisible();
    await expectNoPageOverflow(page);
  }

  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/');
  await page.keyboard.press('Tab');
  const skipLink = page.getByRole('link', { name: 'Skip to content' });
  await expect(skipLink).toBeFocused();
  const skipFocusRing = await skipLink.evaluate((link) => {
    const outline = getComputedStyle(link);
    return outline.outlineStyle !== 'none' && Number.parseFloat(outline.outlineWidth) >= 2;
  });
  expect(skipFocusRing).toBe(true);
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light');
  for (const { text, surface, ratio } of await textContrast(page)) {
    expect(ratio, `Light ${text} on ${surface}`).toBeGreaterThanOrEqual(4.5);
  }

  await page.getByRole('button', { name: 'Dark mode', exact: true }).click();
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
  await page.reload();
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
  for (const { text, surface, ratio } of await textContrast(page)) {
    expect(ratio, `Dark ${text} on ${surface}`).toBeGreaterThanOrEqual(4.5);
  }
  await expectNoPageOverflow(page);
  expect(errors).toEqual([]);
});

test('member navigation keeps mobile keyboard focus and desktop destinations', async ({ page, request, baseURL }) => {
  if (new URL(baseURL).port === '3000') throw new Error('Run the account fixture on the isolated browser stack.');
  await page.setViewportSize({ width: 390, height: 844 });
  const member = await verifiedAccount(page, request, 'Navigation browser fixture');
  await signIn(page, member);

  const trigger = page.getByRole('button', { name: 'Navigation', exact: true });
  const triggerState = page.locator('button[aria-controls="workspace-navigation"]');
  const drawer = page.getByRole('dialog', { name: 'Navigation', exact: true });
  await expect(trigger).toBeVisible();
  const triggerSize = await trigger.boundingBox();
  expect(triggerSize?.width).toBeGreaterThanOrEqual(24);
  expect(triggerSize?.height).toBeGreaterThanOrEqual(24);
  await expect(trigger).toHaveAttribute('aria-expanded', 'false');
  await expectNoPageOverflow(page);

  await trigger.focus();
  await page.keyboard.press('Enter');
  await expect(drawer).toBeVisible();
  await expect(triggerState).toHaveAttribute('aria-expanded', 'true');
  await expect.poll(() => drawer.evaluate((dialog) => dialog.contains(document.activeElement))).toBe(true);
  await page.keyboard.press('Tab');
  await expect.poll(() => drawer.evaluate((dialog) => dialog.contains(document.activeElement))).toBe(true);
  await page.keyboard.press('Escape');
  await expect(drawer).toBeHidden();
  await expect(trigger).toBeFocused();
  await expect(trigger).toHaveAttribute('aria-expanded', 'false');

  await page.keyboard.press('Space');
  await expect(drawer).toBeVisible();
  await expect(drawer.getByRole('link', { name: 'Administration', exact: true })).toHaveCount(0);
  await expect(drawer.getByRole('link', { name: 'Creator Studio', exact: true })).toHaveCount(0);
  const saved = drawer.getByRole('link', { name: 'Saved posts', exact: true });
  await saved.focus();
  await page.keyboard.press('Enter');
  await expect(page).toHaveURL(/\/saved$/);
  await expect(drawer).toBeHidden();
  await expect(page.getByRole('heading', { name: 'Saved posts', exact: true })).toBeVisible();
  await expectNoPageOverflow(page);

  for (const width of [360, 768]) {
    await page.setViewportSize({ width, height: 900 });
    await expect(trigger).toBeVisible();
    await expectNoPageOverflow(page);
  }
  for (const width of [1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await expect(trigger).toBeHidden();
    await expect(page.getByRole('link', { name: 'Discover creators', exact: true }).first()).toBeVisible();
    await expect(page.getByRole('link', { name: 'Saved posts', exact: true })).toHaveAttribute('aria-current', 'page');
    await expectNoPageOverflow(page);
  }
});
