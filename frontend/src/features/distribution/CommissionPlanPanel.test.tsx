import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as distributionApi from '@/api/distribution';
import type { ProductSummary } from '@/api/types';
import { CommissionPlanPanel } from './CommissionPlanPanel';

vi.mock('@/api/distribution');

const products: ProductSummary[] = [
  { productId: 'p-edu', productCode: 'ELIMU-01', productName: 'Elimu Cover', category: 'EDUCATION_SAVINGS', status: 'ACTIVE' },
];

describe('CommissionPlanPanel', () => {
  beforeEach(() => {
    vi.mocked(distributionApi.listProposedCommissionPlans).mockResolvedValue([]);
    vi.mocked(distributionApi.getApplicablePlan).mockRejectedValue({ kind: 'notFound', title: 'Not found' });
  });

  it('shows an education-formula product’s own rates and offers no plan', async () => {
    vi.mocked(distributionApi.getFormulaCommission).mockResolvedValue({
      savingsFirstYearPercent: 2,
      savingsRenewalPercent: 0.5,
      protectionFirstYearPercent: 15,
      protectionRenewalPercent: 5,
    });
    const user = userEvent.setup();
    render(
      <MemoryRouter>
        <CommissionPlanPanel agentId="a-1" products={products} canManage />
      </MemoryRouter>,
    );

    await user.type(screen.getByRole('searchbox', { name: 'Find a product' }), 'elimu');
    await user.click(screen.getByRole('button', { name: 'Elimu Cover (ELIMU-01)' }));

    expect(await screen.findByText('Set by the education formula')).toBeInTheDocument();
    expect(screen.getByText('Savings, year 1').nextSibling).toHaveTextContent('2%');
    expect(screen.getByText('Death cover, later').nextSibling).toHaveTextContent('5%');
    expect(screen.queryByText(/No plan applies/)).not.toBeInTheDocument();
  });
});
