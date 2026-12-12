import { useState } from 'react';

import { Button } from './button';
import { currentTheme, setPageTheme } from '@/shared/lib/theme';

export function ThemeToggle() {
  const [theme, setTheme] = useState(currentTheme);
  const changeTheme = () => {
    const next = theme === 'light' ? 'dark' : 'light';
    setPageTheme(next);
    setTheme(next);
  };
  return (
    <Button
      className="button-quiet theme-button"
      data-current-theme={theme}
      onClick={changeTheme}
    >
      <span className="theme-glyph" aria-hidden="true" />
      <span className="theme-name">
        {theme === 'light' ? 'Dark mode' : 'Light mode'}
      </span>
    </Button>
  );
}
