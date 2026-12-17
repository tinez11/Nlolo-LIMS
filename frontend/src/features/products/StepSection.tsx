import { CircleHelp } from 'lucide-react';
import type { ReactNode } from 'react';
import { Tip } from '@/components/ui/tooltip';

/**
 * A titled part of a publish-form step: a heading, at most one line under it, and the full rule behind a "?" when
 * there is one. Shared by the form and the per-kind term sections, so every step's parts read alike.
 */
export function Section({ title, hint, tip, children }: { title: string; hint?: string | undefined; tip?: string; children: ReactNode }) {
  return (
    <section className="space-y-3">
      <div>
        <h3 className="flex items-center gap-1.5 text-sm font-semibold">
          {title}
          {tip && (
            <Tip content={tip}>
              <button type="button" aria-label={`About ${title.toLowerCase()}`} className="rounded-full text-muted-foreground hover:text-foreground">
                <CircleHelp className="size-3.5" aria-hidden />
              </button>
            </Tip>
          )}
        </h3>
        {hint && <p className="mt-0.5 text-xs text-muted-foreground">{hint}</p>}
      </div>
      {children}
    </section>
  );
}
