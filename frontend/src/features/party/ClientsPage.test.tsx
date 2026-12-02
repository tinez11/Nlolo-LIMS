import { screen } from '@testing-library/react';
import { Route, Routes } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { grantAccess } from '@/test/access';
import { renderScreen } from '@/test/renderScreen';
import { ClientsPage } from './ClientsPage';

vi.mock('@/api/party');

/**
 * "Register a client" on the staff client lists (2026-12-02, .scratch/staff-client-registration): offered to staff who
 * may edit clients, on the tab of the list it is pressed on, and never on the agents' "My clients", which registers
 * from its own "Onboard a customer".
 */
describe('ClientsPage register button', () => {
  function renderList(area?: 'individuals' | 'organisations') {
    return renderScreen(
      <Routes>
        <Route path="/staff/clients/:list" element={<ClientsPage {...(area ? { area } : {})} />} />
      </Routes>,
      { route: `/staff/clients/${area ?? 'mine'}` },
    );
  }

  it('opens an individual registration from Individual clients', () => {
    grantAccess('clients.view', 'clients.edit');
    renderList('individuals');

    expect(screen.getByRole('link', { name: 'Register a client' })).toHaveAttribute('href', '/staff/clients/new');
  });

  it('opens a corporate registration from Corporate & groups', () => {
    grantAccess('clients.view', 'clients.edit');
    renderList('organisations');

    expect(screen.getByRole('link', { name: 'Register a client' }))
      .toHaveAttribute('href', '/staff/clients/new?type=corporate');
  });

  it('is not offered to staff who may only look at clients', () => {
    grantAccess('clients.view');
    renderList('individuals');

    expect(screen.queryByRole('link', { name: 'Register a client' })).not.toBeInTheDocument();
  });

  it("is not on the agents' My clients, which has its own onboarding", () => {
    grantAccess('clients.view', 'clients.edit');
    renderList();

    expect(screen.queryByRole('link', { name: 'Register a client' })).not.toBeInTheDocument();
  });
});
