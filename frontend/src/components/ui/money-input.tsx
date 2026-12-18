import { useCallback, useMemo, useRef, type ChangeEvent, type KeyboardEvent, type Ref } from 'react';
import { groupThousands, stripGrouping } from '@/lib/money';
import { Input, type InputProps } from './input';

/**
 * A money box that shows thousands commas as you type — `100,000,000` — while the form
 * and the API only ever see the plain digits, `100000000`.
 *
 * <b>Why the commas live only in the box.</b> Every money schema in the console checks
 * the backend's own `^-?\d+(\.\d{1,2})?$` (lib/money's AMOUNT_PATTERN), and every request
 * sends the string as typed. Teaching ~50 schemas and requests to strip commas would be
 * fifty places to forget one. So this box does the stripping once, at the edge: what it
 * reports is always the bare amount, and nothing downstream knows commas exist.
 *
 * Two ways to use it, matching the two ways the console's forms hold values:
 *
 * - **react-hook-form:** spread `{...register('amount')}` exactly as on an `Input`.
 *   The register ref is handed a small field handle instead of the DOM element: its
 *   `value` reads back without commas, and a value the form writes (a default, a
 *   `reset`, a `setValue`) is shown with them. That is react-hook-form's documented
 *   custom-register contract (`value`, `focus`), not a patch on its internals.
 * - **useState:** pass `value` (plain digits) and `onValueChange` (called with plain digits).
 *
 * Anything that is not a number shape (a stray letter) is left exactly as typed, so the
 * form's own validation still names the mistake instead of the box hiding it.
 */
export type MoneyInputProps = Omit<InputProps, 'value' | 'defaultValue' | 'type' | 'ref'> & {
  ref?: Ref<MoneyFieldHandle>;
  /** Plain digits (controlled use). */
  value?: string;
  /** Called with plain digits, never with commas. */
  onValueChange?: (amount: string) => void;
};

/** What a register ref receives: a field whose value is the amount without commas. */
export interface MoneyFieldHandle {
  readonly type: 'text';
  readonly name: string;
  value: string;
  focus(): void;
  select(): void;
  setCustomValidity(message: string): void;
  reportValidity(): boolean;
}

/** Where the caret goes in `shown` so that `keep` non-comma characters sit before it. */
function caretAfter(shown: string, keep: number): number {
  if (keep <= 0) return 0;
  let seen = 0;
  for (let i = 0; i < shown.length; i++) {
    if (shown[i] !== ',') seen++;
    if (seen === keep) return i + 1;
  }
  return shown.length;
}

function assignRef<T>(ref: Ref<T> | undefined, value: T | null) {
  if (typeof ref === 'function') ref(value);
  else if (ref) (ref as { current: T | null }).current = value;
}

export function MoneyInput({ ref, value, onValueChange, onChange, onKeyDown, ...props }: MoneyInputProps) {
  const element = useRef<HTMLInputElement | null>(null);

  // One handle for the life of the box: react-hook-form compares it by identity and
  // re-registers the field whenever it changes.
  const handle = useMemo<MoneyFieldHandle>(
    () => ({
      type: 'text',
      get name() {
        return element.current?.name ?? '';
      },
      get value() {
        return element.current ? stripGrouping(element.current.value) : '';
      },
      set value(next: string) {
        if (element.current) element.current.value = groupThousands(String(next ?? ''));
      },
      focus: () => element.current?.focus(),
      select: () => element.current?.select(),
      setCustomValidity: (message: string) => element.current?.setCustomValidity(message),
      reportValidity: () => element.current?.reportValidity() ?? true,
    }),
    [],
  );

  const attach = useCallback(
    (node: HTMLInputElement | null) => {
      element.current = node;
      assignRef(ref, node ? handle : null);
    },
    [ref, handle],
  );

  function handleChange(event: ChangeEvent<HTMLInputElement>) {
    const input = event.currentTarget;
    const typed = input.value;
    const caret = input.selectionStart ?? typed.length;
    const keep = stripGrouping(typed.slice(0, caret)).length;
    const shown = groupThousands(typed);
    if (shown !== typed) {
      input.value = shown;
      // Only move the caret of a focused box: in some browsers setting a selection on
      // an unfocused input pulls focus to it.
      if (document.activeElement === input) {
        const at = caretAfter(shown, keep);
        input.setSelectionRange(at, at);
      }
    }
    onChange?.(event);
    onValueChange?.(stripGrouping(shown));
  }

  // Backspace just after a comma (or Delete just before one) would remove only the comma,
  // which the next keystroke's grouping puts straight back: the key would seem dead. Step
  // the caret over the comma first, so the key takes the digit beside it instead.
  function handleKeyDown(event: KeyboardEvent<HTMLInputElement>) {
    const input = event.currentTarget;
    const at = input.selectionStart;
    if (at !== null && at === input.selectionEnd) {
      if (event.key === 'Backspace' && input.value[at - 1] === ',') input.setSelectionRange(at - 1, at - 1);
      if (event.key === 'Delete' && input.value[at] === ',') input.setSelectionRange(at + 1, at + 1);
    }
    onKeyDown?.(event);
  }

  return (
    <Input
      {...props}
      ref={attach}
      onKeyDown={handleKeyDown}
      type="text"
      inputMode={props.inputMode ?? 'decimal'}
      autoComplete={props.autoComplete ?? 'off'}
      // The example reads the way the typed amount will: 100,000,000, not 100000000. A worded one is left as it is.
      placeholder={props.placeholder !== undefined && /^-?[\d,]+(\.\d*)?$/.test(props.placeholder)
        ? groupThousands(props.placeholder)
        : props.placeholder}
      {...(value !== undefined ? { value: groupThousands(value) } : {})}
      onChange={handleChange}
    />
  );
}
