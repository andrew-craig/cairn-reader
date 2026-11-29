import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import Login from './Login';

vi.mock('../contexts/AuthContext', () => ({ useAuth: () => ({ login: vi.fn() }) }));

function renderLogin(url: string) {
  return render(
    <MemoryRouter initialEntries={[url]}>
      <Login />
    </MemoryRouter>,
  );
}

// The hosted marketing site's "Get started" links to /login?mode=register.
describe('Login initial mode', () => {
  it('opens on the Login tab by default', () => {
    renderLogin('/login');

    expect(screen.getByRole('tab', { name: 'Login' }).getAttribute('aria-selected')).toBe('true');
    expect(screen.getByRole('button', { name: 'Login' })).toBeTruthy();
  });

  it('opens on the Register tab with ?mode=register', () => {
    renderLogin('/login?mode=register');

    expect(screen.getByRole('tab', { name: 'Register' }).getAttribute('aria-selected')).toBe('true');
    expect(screen.getByRole('button', { name: 'Create account' })).toBeTruthy();
  });
});
