import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useState } from 'react';
import { useForm } from 'react-hook-form';
import { describe, expect, it, vi } from 'vitest';
import { groupThousands, stripGrouping } from '@/lib/money';
import { MoneyInput } from './money-input';

describe('groupThousands', () => {
  it.each([
    ['', ''],
    ['5', '5'],
    ['1000', '1,000'],
    ['100000000', '100,000,000'],
    ['1234567.5', '1,234,567.5'],
    ['12.', '12.'],
    ['-250000.00', '-250,000.00'],
    ['1,2,3,4', '1,234'],
    ['12a4', '12a4'],
  ])('%s shows as %s', (typed, shown) => {
    expect(groupThousands(typed)).toBe(shown);
  });

  it('strips back to the plain amount', () => {
    expect(stripGrouping('100,000,000.50')).toBe('100000000.50');
  });
});

function RegisteredForm({ onSubmit, initial = '' }: { onSubmit: (v: { amount: string }) => void; initial?: string }) {
  const { register, handleSubmit, reset } = useForm<{ amount: string }>({ defaultValues: { amount: initial } });
  return (
    <form onSubmit={handleSubmit(onSubmit)}>
      <label>
        Amount
        <MoneyInput {...register('amount')} />
      </label>
      <button type="button" onClick={() => reset({ amount: '2500000' })}>
        Reset
      </button>
      <button type="submit">Save</button>
    </form>
  );
}

describe('MoneyInput with react-hook-form', () => {
  it('shows commas while typing and submits the plain digits', async () => {
    const onSubmit = vi.fn();
    render(<RegisteredForm onSubmit={onSubmit} />);
    const box = screen.getByRole('textbox', { name: 'Amount' });
    await userEvent.type(box, '100000000');
    expect(box).toHaveValue('100,000,000');
    await userEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(onSubmit.mock.calls[0][0]).toEqual({ amount: '100000000' });
  });

  it('shows a default and a reset with commas', async () => {
    render(<RegisteredForm onSubmit={vi.fn()} initial="1500000" />);
    const box = screen.getByRole('textbox', { name: 'Amount' });
    expect(box).toHaveValue('1,500,000');
    await userEvent.click(screen.getByRole('button', { name: 'Reset' }));
    expect(box).toHaveValue('2,500,000');
  });

  it('keeps the caret in place when a digit is typed in the middle', async () => {
    render(<RegisteredForm onSubmit={vi.fn()} initial="1000" />);
    const box = screen.getByRole<HTMLInputElement>('textbox', { name: 'Amount' });
    // Caret after the "1" of "1,000", then type "2": 12,000 with the caret after the 2.
    await userEvent.type(box, '2', { initialSelectionStart: 1, initialSelectionEnd: 1 });
    expect(box).toHaveValue('12,000');
    expect(box.selectionStart).toBe(2);
  });

  it('backspace just after a comma takes the digit before it', async () => {
    render(<RegisteredForm onSubmit={vi.fn()} initial="1234" />);
    const box = screen.getByRole<HTMLInputElement>('textbox', { name: 'Amount' });
    // "1,234" with the caret just after the comma.
    await userEvent.type(box, '{Backspace}', { initialSelectionStart: 2, initialSelectionEnd: 2 });
    expect(box).toHaveValue('234');
  });

  it('accepts a pasted amount that already has commas', async () => {
    const onSubmit = vi.fn();
    render(<RegisteredForm onSubmit={onSubmit} />);
    const box = screen.getByRole('textbox', { name: 'Amount' });
    await userEvent.click(box);
    await userEvent.paste('3,000,000.50');
    expect(box).toHaveValue('3,000,000.50');
    await userEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(onSubmit.mock.calls[0][0]).toEqual({ amount: '3000000.50' });
  });
});

function StateForm({ onAmount }: { onAmount: (v: string) => void }) {
  const [amount, setAmount] = useState('');
  return (
    <label>
      Amount
      <MoneyInput
        value={amount}
        onValueChange={(v) => {
          setAmount(v);
          onAmount(v);
        }}
      />
    </label>
  );
}

describe('MoneyInput examples', () => {
  it('shows a number example with commas and leaves a worded one alone', () => {
    render(
      <>
        <MoneyInput aria-label="Target" placeholder="100000000" />
        <MoneyInput aria-label="Fee" placeholder="Optional, like 5,000" />
      </>,
    );
    expect(screen.getByRole('textbox', { name: 'Target' })).toHaveAttribute('placeholder', '100,000,000');
    expect(screen.getByRole('textbox', { name: 'Fee' })).toHaveAttribute('placeholder', 'Optional, like 5,000');
  });
});

describe('MoneyInput with useState', () => {
  it('holds the plain digits while showing commas', async () => {
    const onAmount = vi.fn();
    render(<StateForm onAmount={onAmount} />);
    const box = screen.getByRole('textbox', { name: 'Amount' });
    await userEvent.type(box, '50000');
    expect(box).toHaveValue('50,000');
    expect(onAmount).toHaveBeenLastCalledWith('50000');
  });
});
