<script lang="ts">
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { people, rateOn, type Grade, type Person, type Rate } from '../people.svelte';
  import { getJson, HttpError, postJson } from '../api/http';

  const grades = $derived(people.grades);
  const PCT = /^\d{1,7}(\.\d{1,2})?$/;
  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  /** The months (yyyy-mm) of the sheet's today's calendar year, for the rate calendar. */
  const calendarMonths = $derived(
    Array.from({ length: 12 }, (_, i) => `${session.today.slice(0, 4)}-${String(i + 1).padStart(2, '0')}`));

  let grade = $state<Grade>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let formError = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    if (!PCT.test(pct.trim())) {
      formError = 'Type a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    const fromDate = from.trim();
    if (fromDate !== '' && !DATE.test(fromDate)) {
      formError = 'Type the from-date as yyyy-mm-dd, or leave it blank.';
      return;
    }
    const toDate = to.trim();
    if (toDate !== '' && !DATE.test(toDate)) {
      formError = 'Type the to-date as yyyy-mm-dd, or leave it blank.';
      return;
    }
    if (fromDate !== '' && toDate !== '' && toDate < fromDate) {
      formError = 'The to-date must not be before the from-date.';
      return;
    }
    saving = true;
    try {
      people.rates = await postJson<Rate[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/rates`, { grade, pct: pct.trim(), from: fromDate, to: toDate });
    } catch {
      formError = 'The rate could not be set.';
    } finally {
      saving = false;
    }
  }

  let withdrawing = $state(false);

  /** A steward withdraws the newest version of a rate: the version before it applies again, or the rate is gone. */
  async function withdraw(r: Rate): Promise<void> {
    if (withdrawing) return;
    formError = '';
    withdrawing = true;
    try {
      people.rates = await postJson<Rate[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/rates/withdraw`, { grade: r.grade, from: r.from ?? '' });
    } catch (e) {
      formError = e instanceof HttpError && e.status === 403
        ? 'Only a steward can withdraw a rate.'
        : 'The rate could not be withdrawn.';
    } finally {
      withdrawing = false;
    }
  }

  let importText = $state('');
  let importError = $state('');
  /** How many rates the last import set (null while none has run, or while one runs). */
  let importSet = $state<number | null>(null);
  let importing = $state(false);

  /** The rate import box: a rate per line of grade,rate,from,to; all or nothing. */
  async function importRates(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importing) return;
    importError = '';
    importSet = null;
    if (importText.trim() === '') {
      importError = 'Paste at least one line of grade,rate,from,to.';
      return;
    }
    importing = true;
    try {
      const res = await postJson<{ set: number; rates: Rate[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/rates/import`, { text: importText });
      people.rates = res.rates;
      importText = '';
      importSet = res.set;
    } catch {
      importError = 'The rates could not be set: every line needs a grade A, B or C, a percent of 0.00 or more with up to two decimals, and from- and to-dates as yyyy-mm-dd (or blank), the to-date not before the from-date.';
    } finally {
      importing = false;
    }
  }

  let retireGrade = $state<Grade>('A');
  let gradeError = $state('');
  let retiring = $state(false);

  /** Retires the chosen grade: it can no longer be chosen; people on it keep it. */
  async function retire(): Promise<void> {
    if (retiring) return;
    gradeError = '';
    if (people.retiredGrades.includes(retireGrade)) {
      gradeError = `Grade ${retireGrade} is retired already.`;
      return;
    }
    retiring = true;
    try {
      people.retiredGrades = await postJson<Grade[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/grades/retire`, { grade: retireGrade });
    } catch {
      gradeError = `Grade ${retireGrade} could not be retired.`;
    } finally {
      retiring = false;
    }
  }

  let newGrade = $state('');
  let adding = $state(false);

  /** Adds a grade: a code of one to three capital letters not yet a grade. */
  async function addGrade(): Promise<void> {
    if (adding) return;
    gradeError = '';
    const code = newGrade.trim();
    if (!/^[A-Z]{1,3}$/.test(code)) {
      gradeError = 'Type a grade as one to three capital letters.';
      return;
    }
    if (people.grades.includes(code)) {
      gradeError = `Grade ${code} is a grade already.`;
      return;
    }
    adding = true;
    try {
      people.grades = await postJson<Grade[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/grades`, { grade: code });
      newGrade = '';
    } catch {
      gradeError = `Grade ${code} could not be added.`;
    } finally {
      adding = false;
    }
  }

  let mergeFrom = $state<Grade>('A');
  let mergeInto = $state<Grade>('B');
  /** The last merge done, as "<from> into <into>: <people regraded>" (blank while none, or while one runs). */
  let merged = $state('');
  let merging = $state(false);

  function mergeChanged(): void {
    gradeError = '';
  }

  /** Merges a grade into another, retroactively: everyone on it today is given the other, and all their records on the merged grade become the other. */
  async function merge(): Promise<void> {
    if (merging) return;
    gradeError = '';
    merged = '';
    if (mergeFrom === mergeInto) {
      gradeError = 'Choose two different grades to merge.';
      return;
    }
    merging = true;
    const from = mergeFrom;
    const into = mergeInto;
    try {
      const res = await postJson<{ changed: number; people: Person[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/grades/merge`, { from, into });
      for (const saved of res.people) {
        const p = people.list.find((x) => x.id === saved.id);
        if (p) {
          p.grade = saved.grade;
          p.grades = saved.grades;
          p.version = saved.version;
        }
      }
      merged = `${from} into ${into}: ${res.changed}`;
    } catch (e) {
      gradeError = e instanceof HttpError && e.status === 403
        ? 'Only a steward can merge grades.'
        : `Grade ${from} could not be merged into ${into}.`;
    } finally {
      merging = false;
    }
  }

  let previewGrade = $state<Grade>('A');
  let previewPct = $state('');
  let previewError = $state('');
  let previewResult = $state<{ count: number; diff: string } | null>(null);
  let previewing = $state(false);

  function previewChanged(): void {
    previewError = '';
    previewResult = null;
  }

  async function preview(): Promise<void> {
    if (previewing) return;
    previewError = '';
    previewResult = null;
    const text = previewPct.trim();
    if (!PCT.test(text)) {
      previewError = 'Type a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    previewing = true;
    try {
      previewResult = await getJson<{ count: number; diff: string }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/rates/preview?grade=${previewGrade}&pct=${encodeURIComponent(text)}`);
    } catch {
      previewError = 'The preview could not be made.';
    } finally {
      previewing = false;
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>
  <table data-testid="rates-list">
    <thead><tr><th>Grade</th><th>From</th><th>To</th><th>Rate (%)</th><th>Versions</th><th></th></tr></thead>
    <tbody>
      {#each people.rates as r (`${r.grade}-${r.from ?? 'start'}`)}
        <tr data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
          <td>{r.grade}</td>
          <td data-testid="rate-from">{r.from ?? ''}</td>
          <td data-testid="rate-to">{r.to ?? ''}</td>
          <td data-testid="rate-pct">{fig(r.pct)}</td>
          <td data-testid="rate-version">{r.version}</td>
          <td>
            <button type="button" data-testid="rate-withdraw" disabled={withdrawing} onclick={() => withdraw(r)}>Withdraw</button>
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
  <p>
    In force on {session.today}:
    {#each grades as g (g)}
      {g} <strong data-testid="rate-current-{g}">{fig(rateOn(g, session.today) ?? 'n/a')}</strong>{' '}
    {/each}
  </p>

  <table data-testid="rate-calendar">
    <caption>Rate on the first of each month of {session.today.slice(0, 4)}</caption>
    <thead>
      <tr><th>Grade</th>{#each calendarMonths as m (m)}<th>{m.slice(5)}</th>{/each}</tr>
    </thead>
    <tbody>
      {#each grades as g (g)}
        <tr>
          <th>{g}</th>
          {#each calendarMonths as m (m)}
            <td data-testid="rate-month-{g}-{m}">{fig(rateOn(g, `${m}-01`) ?? 'n/a')}</td>
          {/each}
        </tr>
      {/each}
    </tbody>
  </table>

  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (formError = '')}>
        {#each grades as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Rate (%)
      <input data-testid="rate-form-pct" bind:value={pct} oninput={() => (formError = '')} />
    </label>
    <label>
      From (yyyy-mm-dd, blank for always)
      <input data-testid="rate-form-from" bind:value={from} oninput={() => (formError = '')} />
    </label>
    <label>
      To (yyyy-mm-dd, blank for no end)
      <input data-testid="rate-form-to" bind:value={to} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if formError}<p data-testid="rate-form-error">{formError}</p>{/if}
  </form>

  <form data-testid="import-rates-box" onsubmit={importRates}>
    <label>
      Import rates (grade,rate,from,to per line; from and to may be left out)
      <textarea data-testid="import-rates" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="submit" data-testid="import-rates-submit" disabled={importing}>Set rates</button>
    {#if importSet !== null}Set <strong data-testid="import-rates-set">{importSet}</strong>{/if}
    {#if importError}<p data-testid="import-rates-error">{importError}</p>{/if}
  </form>

  <div data-testid="grades">
    <h3>Grades</h3>
    <table>
      <thead><tr><th>Grade</th><th>Retired</th></tr></thead>
      <tbody>
        {#each grades as g (g)}
          <tr data-testid="grade-row-{g}">
            <td>{g}</td>
            <td data-testid="grade-retired">{people.retiredGrades.includes(g) ? 'yes' : 'no'}</td>
          </tr>
        {/each}
      </tbody>
    </table>
    <label>
      New grade
      <input data-testid="grade-add-code" bind:value={newGrade} oninput={() => (gradeError = '')} />
    </label>
    <button type="button" data-testid="grade-add" disabled={adding} onclick={addGrade}>Add grade</button>
    <label>
      Grade
      <select data-testid="grade-retire-select" bind:value={retireGrade} onchange={() => (gradeError = '')}>
        {#each grades as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <button type="button" data-testid="grade-retire" disabled={retiring} onclick={retire}>Retire grade</button>
    <label>
      Merge
      <select data-testid="grade-merge-from" bind:value={mergeFrom} onchange={mergeChanged}>
        {#each grades as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      into
      <select data-testid="grade-merge-into" bind:value={mergeInto} onchange={mergeChanged}>
        {#each grades as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <button type="button" data-testid="grade-merge" disabled={merging} onclick={merge}>Merge grade</button>
    <span data-testid="grade-merged">{merged}</span>
    {#if gradeError}<p data-testid="grade-error">{gradeError}</p>{/if}
  </div>

  <div data-testid="rate-preview-panel">
    <h3>Preview a rate</h3>
    <label>
      Grade
      <select data-testid="rate-preview-grade" bind:value={previewGrade} onchange={previewChanged}>
        {#each grades as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Rate (%)
      <input data-testid="rate-preview-pct" bind:value={previewPct} oninput={previewChanged} />
    </label>
    <button type="button" data-testid="rate-preview" disabled={previewing} onclick={preview}>Preview</button>
    {#if previewResult}
      <p>
        Claims whose due would change: <strong data-testid="rate-preview-count">{previewResult.count}</strong>,
        difference <strong data-testid="rate-preview-diff">{fig(previewResult.diff)}</strong>
      </p>
    {/if}
    {#if previewError}<p data-testid="rate-preview-error">{previewError}</p>{/if}
  </div>
</section>
