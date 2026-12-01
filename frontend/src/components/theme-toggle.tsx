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
    <Button className="button-quiet theme-button" onClick={changeTheme}>
      {theme === 'light' ? 'Dark mode' : 'Light mode'}
    </Button>
  );
}
