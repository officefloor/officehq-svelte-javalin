<script lang="ts" module>
  import { grades, type Grade } from '../grades.svelte';
  export { grades, type Grade };
  // `from` is the date the rate applies from (yyyy-mm-dd); null when it applies from the start.
  // `to` is the date it applies through; null (or absent) when it has no end.
  // `version` is the rate's version count: setting it again for the same grade and from-date adds a version.
  // `level` is absent (0) for a rate set on this sheet, 1 for one set on its parent, 2 on the parent's parent, 3 above that;
  // a cloned sheet's levels go on with the sheet it was cloned from (its own, its parents', then its source's, and so on).
  // `after` is set on a forward-only rate (saved with a from-date on or after the sheet's today): it applies
  // only to claims added after it was saved, those whose `added` number is greater; null applies to every claim.
  // `older` are the versions it replaced, oldest first: a claim added before a forward-only version goes by
  // the newest version that applied to it.
  export type RateVersion = { version: number; pct: string; to?: string | null; after?: number | null };
  export type Rate = {
    grade: Grade;
    from: string | null;
    pct: string;
    to?: string | null;
    version?: number;
    level?: number;
    after?: number | null;
    older?: RateVersion[];
  };
  /** How many levels up a sheet's rates are looked for. */
  export const LEVELS = 3;

  /**
   * The percent of the grade's rate in force on `date`: the sheet's own when one is in force, else its
   * parent's, then the parent's parent, up to LEVELS levels up, then (for a clone) the sheet it was cloned
   * from and so on; undefined when none is.
   */
  export function rateOn(rates: Rate[], grade: Grade, date: string): string | undefined {
    return rateFor(rates, grade, date, undefined);
  }

  /**
   * {@link rateOn} for a claim added with the number `added`: each rate goes by its newest version that
   * applies to the claim (a forward-only version applies only to claims added after it), and a rate with
   * none is left out. With `added` undefined, every rate goes by its newest version (the rate in force).
   */
  export function rateFor(rates: Rate[], grade: Grade, date: string, added: number | undefined): string | undefined {
    const applying = added === undefined ? rates : rates.flatMap((r) => versionFor(r, added));
    const top = applying.reduce((m, r) => Math.max(m, r.level ?? 0), 0);
    for (let level = 0; level <= top; level++) {
      const pct = rateAt(applying, grade, date, level);
      if (pct !== undefined) return pct;
    }
    return undefined;
  }

  /** The rate as it stands for a claim added with the number: its newest version that applies to it; none when none does. */
  function versionFor(rate: Rate, added: number): Rate[] {
    const applies = (after: number | null | undefined) => after == null || after < added;
    if (applies(rate.after)) return [rate];
    const older = rate.older ?? [];
    for (let i = older.length - 1; i >= 0; i--) {
      const v = older[i];
      if (applies(v.after)) return [{ ...rate, pct: v.pct, to: v.to ?? null, version: v.version, after: v.after ?? null }];
    }
    return [];
  }

  /**
   * The percent of the grade's rate at a level in force on `date`: the one whose from-date is the latest on or
   * before it (a rate with no from-date applies from the start); undefined when none applies, or when
   * that rate's to-date is before `date`.
   */
  function rateAt(rates: Rate[], grade: Grade, date: string, level: number): string | undefined {
    let best: Rate | undefined;
    for (const r of rates) {
      if (r.grade !== grade || (r.level ?? 0) !== level || (r.from !== null && r.from > date)) continue;
      if (best === undefined || (best.from ?? '') < (r.from ?? '')) best = r;
    }
    if (best === undefined || (best.to != null && best.to < date)) return undefined;
    return best.pct;
  }

  // A grade a person has from a date (yyyy-mm-dd); `from` is null for the first, which applies from the start.
  export type DatedGrade = { from: string | null; grade: Grade };

  /** The grade in force on `date`: the one whose from-date is the latest on or before it. */
  export function gradeOn(grades: DatedGrade[], date: string): Grade | undefined {
    let best: DatedGrade | undefined;
    for (const g of grades) {
      if (g.from !== null && g.from > date) continue;
      if (best === undefined || (best.from ?? '') < (g.from ?? '')) best = g;
    }
    return best?.grade;
  }

  /** Whether two rates are for the same grade and from-date. */
  export function sameKey(a: Rate, b: Rate): boolean {
    return a.grade === b.grade && a.from === b.from;
  }
</script>

<script lang="ts">
  import { fig, showCents } from '../locale.svelte';
  import { getJson, postJson } from '../api/http';
  import { RATE } from '../money';

  // The sheet's rates, the one in force on the sheet's today for each grade, and the form that sets
  // one. `rates` holds the sheet's own and those inherited from its ancestors (each with its level);
  // only its own are listed. `onset` hands a rate the server stored back to the owner of the rates;
  // `onwithdrawn` hands back a withdrawn rate's grade and from-date with the version in force again (null: gone).
  let {
    sheetId,
    rates,
    today,
    onset,
    onwithdrawn,
  }: {
    sheetId: string;
    rates: Rate[];
    today: string;
    onset: (rate: Rate) => void;
    onwithdrawn: (grade: Grade, from: string | null, rate: Rate | null) => void;
  } = $props();

  let formGrade = $state<Grade>('A');
  let formPct = $state('');
  let formFrom = $state('');
  let formTo = $state('');
  let formError = $state('');
  let saving = $state(false);

  const sorted = $derived(
    rates.filter((r) => (r.level ?? 0) === 0).sort((a, b) => a.grade.localeCompare(b.grade) || (a.from ?? '').localeCompare(b.from ?? '')),
  );
  // The rate calendar: the first day of each month of the sheet's today's calendar year (yyyy-mm-01).
  const months = $derived(
    Array.from({ length: 12 }, (_, i) => `${today.slice(0, 4)}-${String(i + 1).padStart(2, '0')}-01`),
  );

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/rates`);

  // The preview: what a candidate rate for a grade would change in the open claims' dues. Nothing is saved.
  type Preview = { count: number; diff: string };
  let previewGrade = $state<Grade>('A');
  let previewPct = $state('');
  let previewError = $state('');
  let previewResult = $state<Preview | null>(null);
  let previewing = $state(false);

  // A result belongs to the sheet it was figured for: loading another sheet clears it.
  $effect.pre(() => {
    void sheetId;
    previewResult = null;
    previewError = '';
  });

  // A changed candidate makes the shown preview stale: it is cleared with any error.
  function previewChanged(): void {
    previewError = '';
    previewResult = null;
  }

  async function preview(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (previewing) return;
    previewError = '';
    previewResult = null;
    const pct = previewPct.trim();
    if (!RATE.test(pct)) {
      previewError = 'Type a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    const path = `${base}/preview?grade=${encodeURIComponent(previewGrade)}&pct=${encodeURIComponent(pct)}`;
    const forBase = base;
    previewing = true;
    try {
      const result = await getJson<Preview>(path);
      if (forBase === base) previewResult = result;
    } catch {
      if (forBase === base) previewError = 'The preview could not be made.';
    } finally {
      previewing = false;
    }
  }

  // The rate import: lines of grade,rate,from,to, all checked before any is set.
  let importText = $state('');
  let importSet = $state<number | null>(null);
  let importError = $state('');
  let importing = $state(false);

  $effect.pre(() => {
    void sheetId;
    importSet = null;
    importError = '';
  });

  async function importRates(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importing) return;
    importError = '';
    importSet = null;
    const path = `${base}/import`;
    importing = true;
    try {
      const result = await postJson<{ set: number; rates: Rate[] }>(path, { text: importText });
      if (path === `${base}/import`) {
        for (const r of result.rates) onset(r);
        importSet = result.set;
        importText = '';
      }
    } catch {
      if (path === `${base}/import`) importError = 'The rates could not be imported: every line must be grade,rate,from,to as the rate form takes it.';
    } finally {
      importing = false;
    }
  }

  // Withdraw a rate's newest version (a steward only); a refusal shows on the rate form's error.
  let withdrawing = $state(false);

  async function withdraw(rate: Rate): Promise<void> {
    if (withdrawing) return;
    formError = '';
    const path = `${base}/withdraw`;
    withdrawing = true;
    try {
      const result = await postJson<{ rate: Rate | null }>(path, { grade: rate.grade, from: rate.from ?? '' });
      if (path === `${base}/withdraw`) onwithdrawn(rate.grade, rate.from, result.rate);
    } catch {
      if (path === `${base}/withdraw`) formError = 'The rate could not be withdrawn: only a steward may withdraw a rate.';
    } finally {
      withdrawing = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const pct = formPct.trim();
    if (!RATE.test(pct)) {
      formError = 'Type a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    const from = formFrom.trim();
    if (from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      formError = 'Type a from-date as yyyy-mm-dd, or leave it empty for from the start.';
      return;
    }
    const to = formTo.trim();
    if (to && !/^\d{4}-\d{2}-\d{2}$/.test(to)) {
      formError = 'Type a to-date as yyyy-mm-dd, or leave it empty for no end.';
      return;
    }
    if (to && from && to < from) {
      formError = 'The to-date cannot be before the from-date.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const saved = await postJson<Rate>(path, { grade: formGrade, pct, from, to });
      if (path === base) {
        onset(saved);
        formPct = '';
        formFrom = '';
        formTo = '';
      }
    } catch {
      if (path === base) formError = 'The rate could not be set.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>

  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={formGrade} onchange={() => (formError = '')}>
        {#each grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>
      Percent
      <input data-testid="rate-form-pct" inputmode="decimal" bind:value={formPct} oninput={() => (formError = '')} />
    </label>
    <label>
      From
      <input data-testid="rate-form-from" placeholder="yyyy-mm-dd (empty: from the start)" bind:value={formFrom} oninput={() => (formError = '')} />
    </label>
    <label>
      To
      <input data-testid="rate-form-to" placeholder="yyyy-mm-dd (empty: no end)" bind:value={formTo} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if formError}<p data-testid="rate-form-error">{formError}</p>{/if}
  </form>

  <form data-testid="rate-import-form" onsubmit={importRates}>
    <label>
      Paste rates (grade,rate,from,to — one per line)
      <textarea data-testid="import-rates" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="submit" data-testid="import-rates-submit" disabled={importing}>Import rates</button>
    {#if importSet !== null}<span>Set <strong data-testid="import-rates-set">{importSet}</strong></span>{/if}
    {#if importError}<p data-testid="import-rates-error">{importError}</p>{/if}
  </form>

  <form data-testid="rate-preview-form" onsubmit={preview}>
    <label>
      Grade
      <select data-testid="rate-preview-grade" bind:value={previewGrade} onchange={previewChanged}>
        {#each grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>
      Candidate percent
      <input data-testid="rate-preview-pct" inputmode="decimal" bind:value={previewPct} oninput={previewChanged} />
    </label>
    <button type="submit" data-testid="rate-preview" disabled={previewing}>Preview</button>
    {#if previewResult}
      <p>
        Claims whose due would change: <span data-testid="rate-preview-count">{previewResult.count}</span>;
        difference: <span data-testid="rate-preview-diff">{fig(previewResult.diff)}</span>
      </p>
    {/if}
    {#if previewError}<p data-testid="rate-preview-error">{previewError}</p>{/if}
  </form>

  <table data-testid="rates-list">
    <thead>
      <tr><th>Grade</th><th>Rate on {today} (%)</th></tr>
    </thead>
    <tbody>
      {#each grades as g (g)}
        <tr>
          <td>{g}</td>
          <td data-testid="rate-current-{g}">{fig(rateOn(rates, g, today) ?? 'n/a')}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <table data-testid="rate-calendar">
    <caption>Rate on the first of each month of {today.slice(0, 4)} (%)</caption>
    <thead>
      <tr>
        <th>Grade</th>
        {#each months as m (m)}<th>{m.slice(0, 7)}</th>{/each}
      </tr>
    </thead>
    <tbody>
      {#each grades as g (g)}
        <tr>
          <td>{g}</td>
          {#each months as m (m)}
            <td data-testid="rate-month-{g}-{m.slice(0, 7)}">{fig(rateOn(rates, g, m) ?? 'n/a')}</td>
          {/each}
        </tr>
      {/each}
    </tbody>
  </table>

  <ul data-testid="rate-rows">
    {#each sorted as r (`${r.grade}-${r.from ?? 'start'}`)}
      <li data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
        <span>{r.grade}</span> {r.from === null ? 'from the start' : `from ${r.from}`}:
        <span data-testid="rate-pct">{fig(r.pct)}</span>%{#if r.to}, through <span data-testid="rate-to">{r.to}</span>{/if}
        (version <span data-testid="rate-version">{r.version ?? 1}</span>)
        <button type="button" data-testid="rate-withdraw" disabled={withdrawing} onclick={() => withdraw(r)}>Withdraw</button>
      </li>
    {/each}
  </ul>
</section>
