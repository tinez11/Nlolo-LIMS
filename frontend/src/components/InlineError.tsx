import { useEffect, useRef, useState, type ReactNode } from 'react';
import type { ApiError } from '@/lib/apiError';
import { cn } from '@/lib/cn';
import { faultOnOurSide } from '@/lib/apiError';

/**
 * A rejected action, shown where the action was taken.
 *
 * Hand-copied into twenty call sites before this file, each printing the trace id at 10px
 * and 80% opacity on the danger ground -- the one string a support call needs to close was
 * the least legible text on the screen. It is labelled, full strength and `select-all` here,
 * so a staff member can read it out or copy it in one click.
 *
 * `ErrorPanel` is the other error surface and stays separate: it replaces a whole region
 * whose READ failed. This one sits beside a form whose WRITE failed, and the form stays.
 *
 * <p><b>It goes away as the person corrects the form (2026-10-20).</b> A server's refusal --
 * "Client reference BLIC001 already belongs to another client" -- used to stay on screen until
 * Submit was pressed again, so the form went on saying it was wrong after it had been put right.
 * Now the first edit inside the same form -- its `<form>`, else the nearest `data-edit-scope`
 * container (a form laid out without one), else the panel it sits in -- hides it; submitting again shows the server's answer to the
 * corrected form, which is the only way to know it is now acceptable. A different error -- told
 * apart by its words and its reference, never by object identity, which a re-render changes --
 * always shows. Every form in the console gets this from here rather than one at a time. A picker chosen in a portal
 * outside the form (agent, client, date) tells the form through `announceEdit`, and a click-chosen toggle counts as an
 * edit, since neither raises an input or change the form hears (2026-12-18: an agent was named and the refusal asking
 * for one stayed).
 *
 * `sticky` is for an error that is not the result of the form's own submission -- a product
 * version or a list that could not be READ while the form is open -- which typing elsewhere
 * does nothing to resolve, so it must not disappear.
 */
export function InlineError({
  error,
  lead,
  children,
  className,
  sticky = false,
}: {
  /** `status` decides whether the reference is shown: only for a fault on our side (5xx), never for a refusal. */
  error: Pick<ApiError, 'title' | 'detail' | 'traceId'> & { status?: number };
  /**
   * What the person was trying to do, before the server's own words -- "Could not mark it
   * matched". A ProblemDetail says what is wrong with the request, not which of the several
   * actions on the screen sent it, so on a queue where one strip serves every row the lead
   * is the half that names the act.
   */
  lead?: string;
  children?: ReactNode;
  className?: string;
  /** A failed READ shown inside a form: kept until it is resolved, not hidden by editing. */
  sticky?: boolean;
}) {
  const ref = useRef<HTMLDivElement>(null);
  const identity = `${error.title}|${error.detail ?? ''}|${error.traceId ?? ''}`;
  const [dismissed, setDismissed] = useState<string | null>(null);

  useEffect(() => {
    if (sticky) return undefined;
    // The form it answers for: a real <form>, else a container marked as one, else the panel it sits in.
    const here = ref.current;
    const form = here?.closest('form') ?? here?.closest('[data-edit-scope]');
    const scope = form ?? here?.closest('section');
    if (!scope) return undefined;
    // Only an edit the person makes: typing, choosing, ticking. Pressing Submit again is not an
    // edit, so a refusal stays put while the same form is resent.
    const onEdit = () => setDismissed(identity);
    // A choice made by clicking -- a radio-style chip, a switch, a pressed toggle -- raises no input or change, so it
    // is heard as the click on that control (2026-12-18). A plain button (Submit, Cancel, Add) is not a choice, nor is
    // a filter chip (`data-filter`): it narrows a list and sets nothing. A pressed toggle counts only in a real form:
    // in the panel fallback it is a view switch or filter beside a row's error, not the input that was refused.
    const choice = form
      ? '[role="radio"],[role="switch"],[role="checkbox"],[aria-pressed]:not([data-filter])'
      : '[role="radio"],[role="switch"],[role="checkbox"]';
    const onClick = (e: Event) => {
      const target = e.target instanceof Element ? e.target : null;
      if (target?.closest(choice)) {
        onEdit();
      }
    };
    scope.addEventListener('input', onEdit);
    scope.addEventListener('change', onEdit);
    scope.addEventListener('click', onClick);
    return () => {
      scope.removeEventListener('input', onEdit);
      scope.removeEventListener('change', onEdit);
      scope.removeEventListener('click', onClick);
    };
  }, [identity, sticky]);

  if (!sticky && dismissed === identity) return null;

  return (
    <div
      ref={ref}
      role="alert"
      className={cn(
        'rounded-md bg-status-danger-bg px-3 py-2 text-sm text-status-danger-fg',
        className,
      )}
    >
      <p>
        {lead ? `${lead} — ` : ''}
        {error.detail ?? error.title}
      </p>
      {children}
      {/* The reference is for support, and only when something broke on our side (2026-11-14, the user: "users are
          going to use [this], not software engineers"). A refusal -- more than the loan owes, a month that is locked --
          already says what to change; a code beside it only alarms. */}
      {error.traceId && faultOnOurSide(error.status) && (
        <p className="mt-1 text-xs">
          Something went wrong on our side. If it happens again, give support this reference:{' '}
          <span className="font-mono select-all">{error.traceId}</span>
        </p>
      )}
    </div>
  );
}
