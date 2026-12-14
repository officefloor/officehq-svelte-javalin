<script lang="ts" module>
  /**
   * A grade's rate on the sheet: a percent with two decimals ("12.50"), in force from its from-date
   * (YYYY-MM-DD; null: from the beginning of time) until the grade's next one, or through its to-date
   * (null: no end). `version` is how many versions it has had (setting it again keeps the old value as
   * an older version); the rate shown and in force is the newest.
   */
  export type Rate = { grade: string; rate: string; from: string | null; to: string | null; version?: number | null;
    /** Set on a forward-only rate (saved with a from-date on or after the sheet's today): it applies only to claims with a greater seq. */
    seq?: number | null;
    /** The versions a forward-only rate replaced that may still apply to claims added before it, newest first. */
    older?: Rate[];
  };

  /** The version of a rate that applies to a claim with a seq (none given: the rate in force), or null. */
  function versionFor(r: Rate, claimSeq: number | null | undefined): Rate | null {
    if (claimSeq === null || claimSeq === undefined) return r;
    for (const v of [r, ...(r.older ?? [])]) {
      if (v.seq === null || v.seq === undefined || claimSeq > v.seq) return v;
    }
    return null;
  }

  /**
   * The grade's rate in force on a date: the one with the latest from-date on or before it, or null;
   * null too when that rate's to-date is before the date. Given a claim's seq, the rate as it applies
   * to that claim: a forward-only rate saved after the claim was added is passed over.
   */
  export function rateOn(rates: Rate[], grade: string, date: string | null, claimSeq?: number | null): string | null {
    let best: Rate | null = null;
    for (const found of rates) {
      if (found.grade !== grade) continue;
      const r = versionFor(found, claimSeq);
      if (r === null) continue;
      if (r.from !== null && (date === null || r.from > date)) continue;
      if (best === null || (best.from ?? '') < (r.from ?? '')) best = r;
    }
    if (best === null || (best.to !== null && date !== null && best.to < date)) return null;
    return best.rate;
  }

  /**
   * The grade's rate in force on a date on a sheet: the sheet's own, else (with none of its own in
   * force) the first of its ancestors' (`inherited`, the parent's rates first) that has one; or null.
   */
  export function rateInherited(rates: Rate[], inherited: Rate[][], grade: string, date: string | null,
    claimSeq?: number | null): string | null {
    const own = rateOn(rates, grade, date, claimSeq);
    if (own !== null) return own;
    for (const ancestor of inherited) {
      const found = rateOn(ancestor, grade, date, claimSeq);
      if (found !== null) return found;
    }
    return null;
  }
</script>

<script lang="ts">
  import { HttpError, getJson, postJson, putJson } from '../api/http';
  import { validRate, figure } from '../money';
  import { session, figureDay } from '../session.svelte';

  let {
    sheet,
    grades,
    rates,
    inherited = [],
    onsaved,
  }: {
    sheet: string;
    grades: string[];
    rates: Rate[];
    /** The rates of the sheet's ancestors, the parent's first: used for a grade with none of its own in force. */
    inherited?: Rate[][];
    onsaved: (rates: Rate[]) => void;
  } = $props();

  /** The first day of each month of the sheet's today's calendar year (YYYY-MM-01), or none without a today. */
  const calendarMonths = $derived.by(() => {
    const year = figureDay()?.slice(0, 4);
    if (!year) return [];
    return Array.from({ length: 12 }, (_, i) => `${year}-${String(i + 1).padStart(2, '0')}`);
  });

  let grade = $state('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  let previewGrade = $state('A');
  let previewPct = $state('');
  let previewError = $state('');
  let previewing = $state(false);
  let preview: { count: number; diff: string } | null = $state(null);

  let importText = $state('');
  let importError = $state('');
  let importing = $state(false);
  let imported: number | null = $state(null);

  /** Sets every pasted grade,rate,from,to line, or none when any line fails the rate form's rules. */
  async function runImport(): Promise<void> {
    if (importing) return;
    importError = '';
    imported = null;
    importing = true;
    try {
      const result = await postJson<{ set: number; rates: Rate[] }>(
        `/api/sheets/${encodeURIComponent(sheet)}/rates/import`,
        { text: importText },
      );
      onsaved(result.rates);
      imported = result.set;
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: unknown } | null)?.title : undefined;
      importError = typeof title === 'string' && title ? title : 'The rates could not be imported; none were set.';
    } finally {
      importing = false;
    }
  }

  /** Shows what the candidate rate would change for the grade; nothing is saved. */
  async function runPreview(): Promise<void> {
    if (previewing) return;
    previewError = '';
    preview = null;
    if (!validRate(previewPct)) {
      previewError = 'A rate is a percent of 0.00 or more with up to two decimals.';
      return;
    }
    previewing = true;
    try {
      const query = new URLSearchParams({ grade: previewGrade, rate: previewPct.trim() });
      preview = await getJson<{ count: number; diff: string }>(
        `/api/sheets/${encodeURIComponent(sheet)}/rates/preview?${query}`,
      );
    } catch {
      previewError = 'The rate could not be previewed.';
    } finally {
      previewing = false;
    }
  }

  let withdrawing = $state(false);

  /** Withdraws the rate's newest version (a steward only): the one before it applies again, or with none it is gone. */
  async function withdraw(r: Rate): Promise<void> {
    if (withdrawing) return;
    error = '';
    withdrawing = true;
    try {
      onsaved(await postJson<Rate[]>(`/api/sheets/${encodeURIComponent(sheet)}/rates/withdraw`, {
        grade: r.grade,
        from: r.from ?? '',
      }));
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: unknown } | null)?.title : undefined;
      error = typeof title === 'string' && title ? title : 'The rate could not be withdrawn.';
    } finally {
      withdrawing = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    if (!validRate(pct)) {
      error = 'A rate is a percent of 0.00 or more with up to two decimals.';
      return;
    }
    if (from.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from.trim())) {
      error = 'A from-date is YYYY-MM-DD, or blank for from the start.';
      return;
    }
    if (to.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(to.trim())) {
      error = 'A to-date is YYYY-MM-DD, or blank for no end.';
      return;
    }
    if (to.trim() !== '' && from.trim() !== '' && to.trim() < from.trim()) {
      error = 'A to-date is on or after the from-date.';
      return;
    }
    saving = true;
    try {
      onsaved(await putJson<Rate[]>(`/api/sheets/${encodeURIComponent(sheet)}/rates`, {
        grade,
        rate: pct.trim(),
        from: from.trim(),
        to: to.trim(),
      }));
    } catch {
      error = 'The rate could not be saved.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="rates">
  <h3>Rates</h3>
  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>Rate % <input data-testid="rate-form-pct" bind:value={pct} oninput={() => (error = '')} /></label>
    <label>
      From
      <input data-testid="rate-form-from" placeholder="YYYY-MM-DD (blank: from the start)" bind:value={from} oninput={() => (error = '')} />
    </label>
    <label>
      To
      <input data-testid="rate-form-to" placeholder="YYYY-MM-DD (blank: no end)" bind:value={to} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if error}<p data-testid="rate-form-error" role="alert">{error}</p>{/if}
  </form>
  <div data-testid="import-rates-panel">
    <label>
      Import rates (grade,rate,from,to per line)
      <textarea data-testid="import-rates" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="button" data-testid="import-rates-submit" disabled={importing} onclick={runImport}>Import rates</button>
    {#if imported !== null}<p>Set: <span data-testid="import-rates-set">{imported}</span></p>{/if}
    {#if importError}<p data-testid="import-rates-error" role="alert">{importError}</p>{/if}
  </div>
  <div data-testid="rate-preview-panel">
    <label>
      Grade
      <select data-testid="rate-preview-grade" bind:value={previewGrade} onchange={() => { previewError = ''; preview = null; }}>
        {#each grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>Candidate rate % <input data-testid="rate-preview-pct" bind:value={previewPct} oninput={() => { previewError = ''; preview = null; }} /></label>
    <button type="button" data-testid="rate-preview" disabled={previewing} onclick={runPreview}>Preview</button>
    {#if preview}
      <p>
        Claims changed: <span data-testid="rate-preview-count">{preview.count}</span>,
        difference: <span data-testid="rate-preview-diff">{figure(preview.diff)}</span>
      </p>
    {/if}
    {#if previewError}<p data-testid="rate-preview-error" role="alert">{previewError}</p>{/if}
  </div>
  <ul data-testid="rates-list">
    {#each grades as g (g)}
      <li>
        Grade {g}: <strong data-testid="rate-current-{g}">{figure(rateInherited(rates, inherited, g, figureDay()) ?? 'n/a')}</strong>
      </li>
    {/each}
  </ul>
  {#if calendarMonths.length > 0}
    <table data-testid="rate-calendar">
      <caption>Rate calendar {calendarMonths[0].slice(0, 4)} (in force on the 1st)</caption>
      <thead>
        <tr>
          <th scope="col">Grade</th>
          {#each calendarMonths as m (m)}<th scope="col">{m.slice(5)}</th>{/each}
        </tr>
      </thead>
      <tbody>
        {#each grades as g (g)}
          <tr>
            <th scope="row">{g}</th>
            {#each calendarMonths as m (m)}
              <td data-testid="rate-month-{g}-{m}">{figure(rateInherited(rates, inherited, g, `${m}-01`) ?? 'n/a')}</td>
            {/each}
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
  <ul data-testid="rate-rows">
    {#each rates as r (`${r.grade}-${r.from ?? 'start'}`)}
      <li data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
        <span data-testid="rate-grade">{r.grade}</span> from {r.from ?? 'start'}:
        <span data-testid="rate-pct">{figure(r.rate)}</span>
        {#if r.to !== null}through <span data-testid="rate-to">{r.to}</span>{/if}
        {#if r.version != null}(version <span data-testid="rate-version">{r.version}</span>){/if}
        <button type="button" data-testid="rate-withdraw" disabled={withdrawing} onclick={() => withdraw(r)}>Withdraw</button>
      </li>
    {/each}
  </ul>
</section>
