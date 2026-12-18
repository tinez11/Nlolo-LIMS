/**
 * Tells the form around `el` that the person changed a value (2026-12-18).
 *
 * `InlineError` hides a server's refusal on the first edit inside its form, and it hears edits as the `input` and
 * `change` events the form's own fields raise. A picker whose list opens in a portal -- the agent, client and date
 * pickers -- is chosen from outside the form, so the choice raised nothing the form could hear: the user named the
 * agent a refusal asked for and "No agent ... is named" stayed on screen. Called with the picker's trigger, which
 * sits inside the form, when a value is chosen or cleared.
 */
export function announceEdit(el: Element | null | undefined) {
  el?.dispatchEvent(new Event('change', { bubbles: true }));
}
