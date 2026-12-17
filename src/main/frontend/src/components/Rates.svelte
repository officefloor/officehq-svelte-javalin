<script lang="ts">
  import { fig } from '../locale.svelte';
  import { GRADES, money } from '../people.svelte';
  import { rates, rateOn, setRate, previewRate, importRates, withdrawRate, type Rate } from '../rates.svelte';
  import { session } from '../session.svelte';

  let { sheet }: { sheet: string } = $props();

  let grade = $state<string>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  /** The months (YYYY-MM) of the sheet's today's calendar year; none without a today. */
  const months = $derived(
    session.today ? Array.from({ length: 12 }, (_, i) => `${session.today!.slice(0, 4)}-${String(i + 1).padStart(2, '0')}`) : []
  );

  let previewGrade = $state<string>('A');
  let previewPct = $state('');
  let previewError = $state('');
  let preview = $state<{ count: number; diff: string } | null>(null);

  function previewChanged(): void {
    previewError = '';
    preview = null;
  }

  function runPreview(event: SubmitEvent): void {
    event.preventDefault();
    previewChanged();
    try {
      const r = previewRate(previewGrade, previewPct);
      preview = { count: r.count, diff: money(r.diffCents) };
    } catch (e) {
      previewError = (e as Error).message;
    }
  }

  let importText = $state('');
  let importError = $state('');
  let importSet = $state<number | null>(null);
  let importing = $state(false);

  async function submitImport(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importing) return; // a second submit before the first has answered
    importError = '';
    importSet = null;
    importing = true;
    try {
      importSet = await importRates(sheet, importText);
      importText = '';
    } catch (e) {
      importError = (e as Error).message;
    } finally {
      importing = false;
    }
  }

  let withdrawing = $state(false);

  /** Withdraw the rate's newest version; a refusal shows in the rate form's error. */
  async function withdraw(r: Rate): Promise<void> {
    if (withdrawing) return;
    error = '';
    withdrawing = true;
    try {
      await withdrawRate(sheet, r.grade, r.from);
    } catch (e) {
      error = (e as Error).message;
    } finally {
      withdrawing = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await setRate(sheet, grade, pct, from, to);
      pct = '';
      from = '';
      to = '';
    } catch (e) {
      error = (e as Error).message;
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
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>Rate % <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} oninput={() => (error = '')} /></label>
    <label>
      From
      <input data-testid="rate-form-from" placeholder="YYYY-MM-DD (blank: always)" bind:value={from} oninput={() => (error = '')} />
    </label>
    <label>
      To
      <input data-testid="rate-form-to" placeholder="YYYY-MM-DD (blank: no end)" bind:value={to} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if error}<p role="alert" data-testid="rate-form-error">{error}</p>{/if}
  </form>

  <form data-testid="import-rates-form" onsubmit={submitImport}>
    <label>
      Import rates (grade,rate,from,to per line)
      <textarea data-testid="import-rates" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="submit" data-testid="import-rates-submit" disabled={importing}>Import rates</button>
    {#if importSet !== null}<span>Set <strong data-testid="import-rates-set">{fig(importSet)}</strong></span>{/if}
    {#if importError}<p role="alert" data-testid="import-rates-error">{importError}</p>{/if}
  </form>

  <form data-testid="rate-preview-form" onsubmit={runPreview}>
    <label>
      Grade
      <select data-testid="rate-preview-grade" bind:value={previewGrade} onchange={previewChanged}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>Candidate rate % <input data-testid="rate-preview-pct" inputmode="decimal" bind:value={previewPct} oninput={previewChanged} /></label>
    <button type="submit" data-testid="rate-preview">Preview</button>
    {#if preview}
      <p>
        <span data-testid="rate-preview-count">{preview.count}</span> claims would change, by
        <span data-testid="rate-preview-diff">{fig(preview.diff)}</span>
      </p>
    {/if}
    {#if previewError}<p role="alert" data-testid="rate-preview-error">{previewError}</p>{/if}
  </form>

  <ul data-testid="rate-list">
    {#each GRADES as g (g)}
      {@const current = rateOn(g, session.today)}
      <li>
        Grade {g}: <span data-testid="rate-current-{g}">{fig(current ?? 'n/a')}</span>
        <ul>
          {#each rates.list.filter((r) => r.grade === g) as r (r.from ?? 'start')}
            <li data-testid="rate-row-{g}-{r.from ?? 'start'}">
              <span data-testid="rate-pct">{fig(r.pct)}</span>%
              from <span data-testid="rate-from">{r.from ?? 'the start'}</span>
              {#if r.to !== null}through <span data-testid="rate-to">{r.to}</span>{/if}
              (version <span data-testid="rate-version">{r.version}</span>)
              <button type="button" data-testid="rate-withdraw" disabled={withdrawing} onclick={() => withdraw(r)}>Withdraw</button>
            </li>
          {/each}
        </ul>
      </li>
    {/each}
  </ul>

  {#if months.length > 0}
    <table data-testid="rate-calendar">
      <caption>Rate calendar {months[0].slice(0, 4)} (rate in force on the first of each month)</caption>
      <thead>
        <tr>
          <th>Grade</th>
          {#each months as m (m)}<th>{m.slice(5)}</th>{/each}
        </tr>
      </thead>
      <tbody>
        {#each GRADES as g (g)}
          <tr>
            <th>{g}</th>
            {#each months as m (m)}
              <td data-testid="rate-month-{g}-{m}">{fig(rateOn(g, `${m}-01`) ?? 'n/a')}</td>
            {/each}
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
</section>
