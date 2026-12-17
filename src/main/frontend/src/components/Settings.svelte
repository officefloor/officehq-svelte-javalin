<script lang="ts">
  import { getJson, postJson } from '../api/http';

  // The sheet's settings (the clerk limit, the cap, the floor, the terms, each grade's own terms and the late percent) and the roles assigned to user names. A
  // name with no role listed is a clerk. `loaded` changes on every sheet load, so the settings are
  // re-read. `cap` is bound by the owner: the most a person's due-total may be ('' for none). `floor` is bound by the owner: the least a claim's live due may be. `terms` is bound
  // too: the days after a claim's date by which it is due (a grade with terms of its own uses
  // those; a claim's due-by is fixed by the server when it is created); and `latePct`: the percent of an overdue
  // claim's figure charged for every full 30 days it is overdue; and `policyDate`: the date before
  // which a claim rounds half up ('' when none is set: the sheet's today).
  let {
    sheetId,
    loaded,
    cap = $bindable(''),
    floor = $bindable('1.00'),
    terms = $bindable(14),
    latePct = $bindable('0.00'),
    policyDate = $bindable(''),
  }: { sheetId: string; loaded: number; cap?: string; floor?: string; terms?: number; latePct?: string; policyDate?: string } = $props();

  // The period numbering from-date ('' when off): from it on, claims opened are numbered within their period.
  let numberingFrom = $state('');

  type Role = { user: string; role: string };
  type Settings = { clerkLimit: string | null; cap: string; floor: string; terms: number; gradeTerms: Record<string, number>; latePct: string; policyDate: string; periodNumberingFrom: string; roles: Role[] };

  const ROLES = ['clerk', 'steward'];
  const GRADES = ['A', 'B', 'C'];
  const LIMIT = /^\d{1,12}(\.\d{1,2})?$/;
  const DAYS = /^\d{1,5}$/;
  const PERCENT = /^\d{1,3}(\.\d{1,2})?$/;
  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let clerkLimit = $state<string | null>(null);
  let roles = $state<Role[]>([]);
  // The inputs show the values in force once loaded; saving sends each setting that was typed in
  // or that differs from the value in force.
  let limitInput = $state('');
  let limitTouched = false;
  let capInput = $state('');
  let capTouched = false;
  let floorInput = $state('');
  let floorTouched = false;
  let termsInput = $state('');
  let termsTouched = false;
  // Each grade's own terms in days ('' when it uses the sheet's terms), and their inputs.
  let gradeTerms = $state<Record<string, string>>({});
  let gradeTermsInput = $state<Record<string, string>>({});
  let gradeTermsTouched: Record<string, boolean> = {};
  let lateInput = $state('');
  let lateTouched = false;
  let policyInput = $state('');
  let policyTouched = false;
  let numberingInput = $state('');
  let numberingTouched = false;
  let settingsError = $state('');
  let settingsSaving = $state(false);
  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
  let roleSaving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    clerkLimit = null;
    roles = [];
    limitInput = '';
    floorInput = '';
    limitTouched = false;
    cap = '';
    capInput = '';
    capTouched = false;
    floorTouched = false;
    termsInput = '';
    termsTouched = false;
    gradeTerms = {};
    gradeTermsInput = {};
    gradeTermsTouched = {};
    lateInput = '';
    lateTouched = false;
    policyInput = '';
    policyTouched = false;
    numberingFrom = '';
    numberingInput = '';
    numberingTouched = false;
    settingsError = '';
    roleError = '';
    getJson<Settings>(`${path}/settings`)
      .then((s) => {
        if (current) {
          clerkLimit = s.clerkLimit;
          cap = s.cap;
          floor = s.floor;
          terms = s.terms;
          latePct = s.latePct;
          policyDate = s.policyDate;
          roles = s.roles;
          if (!limitTouched) limitInput = s.clerkLimit ?? '';
          if (!capTouched) capInput = s.cap;
          if (!floorTouched) floorInput = s.floor;
          if (!termsTouched) termsInput = String(s.terms);
          gradeTerms = Object.fromEntries(GRADES.map((g) => [g, s.gradeTerms[g] === undefined ? '' : String(s.gradeTerms[g])]));
          for (const g of GRADES) if (!gradeTermsTouched[g]) gradeTermsInput[g] = gradeTerms[g];
          if (!lateTouched) lateInput = s.latePct;
          if (!policyTouched) policyInput = s.policyDate;
          numberingFrom = s.periodNumberingFrom;
          if (!numberingTouched) numberingInput = s.periodNumberingFrom;
        }
      })
      .catch(() => {
        if (current) settingsError = 'The settings could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  async function saveSettings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (settingsSaving) return;
    settingsError = '';
    const limit = limitInput.trim();
    const floorValue = floorInput.trim();
    if (limit !== '' && !LIMIT.test(limit)) {
      settingsError = 'Type the clerk limit as a number with up to two decimals, or leave it blank for no limit.';
      return;
    }
    const capValue = capInput.trim();
    if (capValue !== '' && !LIMIT.test(capValue)) {
      settingsError = 'Type the cap as a number with up to two decimals, or leave it blank for no cap.';
      return;
    }
    if (!LIMIT.test(floorValue) && (floorTouched || floorValue !== '')) {
      settingsError = 'Type the floor as a number with up to two decimals.';
      return;
    }
    const termsValue = termsInput.trim();
    if (!DAYS.test(termsValue) && (termsTouched || termsValue !== '')) {
      settingsError = 'Type the terms as a whole number of days.';
      return;
    }
    for (const g of GRADES) {
      const v = (gradeTermsInput[g] ?? '').trim();
      if (v !== '' && !DAYS.test(v)) {
        settingsError = `Type grade ${g}'s terms as a whole number of days, or leave them blank for the sheet's terms.`;
        return;
      }
    }
    const lateValue = lateInput.trim();
    if ((!PERCENT.test(lateValue) || Number(lateValue) > 100) && (lateTouched || lateValue !== '')) {
      settingsError = 'Type the late percent as a number from 0.00 to 100.00 with up to two decimals.';
      return;
    }
    const policyValue = policyInput.trim();
    if (policyValue !== '' && !DATE.test(policyValue)) {
      settingsError = 'Type the policy date as yyyy-mm-dd, or leave it blank for the sheet\'s today.';
      return;
    }
    const numberingValue = numberingInput.trim();
    if (numberingValue !== '' && !DATE.test(numberingValue)) {
      settingsError = 'Type the period numbering date as yyyy-mm-dd, or leave it blank for none.';
      return;
    }
    const changes: { key: string; value: string }[] = [];
    if (limitTouched || limit !== (clerkLimit ?? '')) changes.push({ key: 'clerk-limit', value: limit });
    if (capTouched || capValue !== cap) changes.push({ key: 'cap', value: capValue });
    if (floorValue !== '' && (floorTouched || floorValue !== floor)) changes.push({ key: 'floor', value: floorValue });
    if (termsValue !== '' && (termsTouched || Number(termsValue) !== terms)) changes.push({ key: 'terms', value: termsValue });
    for (const g of GRADES) {
      const v = (gradeTermsInput[g] ?? '').trim();
      if (gradeTermsTouched[g] || v !== (gradeTerms[g] ?? '')) changes.push({ key: `terms-${g}`, value: v });
    }
    if (lateValue !== '' && (lateTouched || lateValue !== latePct)) changes.push({ key: 'late-pct', value: lateValue });
    if (policyTouched || policyValue !== policyDate) changes.push({ key: 'policy-date', value: policyValue });
    if (numberingTouched || numberingValue !== numberingFrom) changes.push({ key: 'period-numbering-from', value: numberingValue });
    const path = base;
    settingsSaving = true;
    try {
      for (const change of changes) {
        const saved = await postJson<{ key: string; value: string }>(`${path}/settings`, change);
        if (path !== base) return;
        if (saved.key === 'clerk-limit') {
          clerkLimit = saved.value === '' ? null : saved.value;
          limitTouched = false;
        } else if (saved.key === 'cap') {
          cap = saved.value;
          capInput = saved.value;
          capTouched = false;
        } else if (saved.key === 'terms') {
          terms = Number(saved.value);
          termsInput = saved.value;
          termsTouched = false;
        } else if (saved.key.startsWith('terms-')) {
          const g = saved.key.slice('terms-'.length);
          gradeTerms[g] = saved.value;
          gradeTermsInput[g] = saved.value;
          gradeTermsTouched[g] = false;
        } else if (saved.key === 'policy-date') {
          policyDate = saved.value;
          policyInput = saved.value;
          policyTouched = false;
        } else if (saved.key === 'period-numbering-from') {
          numberingFrom = saved.value;
          numberingInput = saved.value;
          numberingTouched = false;
        } else if (saved.key === 'late-pct') {
          latePct = saved.value;
          lateInput = saved.value;
          lateTouched = false;
        } else {
          floor = saved.value;
          floorInput = saved.value;
          floorTouched = false;
        }
      }
    } catch {
      if (path === base) settingsError = 'The settings could not be saved.';
    } finally {
      settingsSaving = false;
    }
  }

  async function saveRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (roleSaving) return;
    roleError = '';
    const user = roleUser.trim();
    const role = roleValue.trim().toLowerCase();
    if (!user) {
      roleError = 'Type a user name.';
      return;
    }
    if (!ROLES.includes(role)) {
      roleError = 'A role is clerk or steward.';
      return;
    }
    const path = base;
    roleSaving = true;
    try {
      const saved = await postJson<Role>(`${path}/roles`, { user, role });
      if (path === base) {
        roles = [...roles.filter((r) => r.user !== saved.user), saved].sort((a, b) => a.user.localeCompare(b.user));
        roleUser = '';
        roleValue = '';
      }
    } catch {
      if (path === base) roleError = 'The role could not be set.';
    } finally {
      roleSaving = false;
    }
  }
</script>

<section data-testid="settings">
  <h2>Settings</h2>

  <form data-testid="settings-form" onsubmit={saveSettings}>
    <label>
      Clerk limit
      <input
        data-testid="setting-clerk-limit"
        inputmode="decimal"
        placeholder="blank: no limit"
        bind:value={limitInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          limitTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          limitTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-clerk-limit-current">{clerkLimit ?? ''}</strong>{clerkLimit === null ? 'no limit' : ''}</span>
    <label>
      Cap
      <input
        data-testid="setting-cap"
        inputmode="decimal"
        placeholder="blank: no cap"
        bind:value={capInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          capTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          capTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-cap-current">{cap}</strong>{cap === '' ? 'no cap' : ''}</span>
    <label>
      Floor
      <input
        data-testid="setting-floor"
        inputmode="decimal"
        placeholder="least live due"
        bind:value={floorInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          floorTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          floorTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-floor-current">{floor}</strong></span>
    <label>
      Terms (days)
      <input
        data-testid="setting-terms"
        inputmode="numeric"
        placeholder="days to pay"
        bind:value={termsInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          termsTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          termsTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-terms-current">{terms}</strong></span>
    {#each GRADES as g (g)}
      <label>
        Terms for grade {g} (days)
        <input
          data-testid="setting-terms-{g}"
          inputmode="numeric"
          placeholder="blank: the sheet's terms"
          bind:value={gradeTermsInput[g]}
          onbeforeinput={() => {
            // also when clearing a field that is already blank, which changes no value
            settingsError = '';
            gradeTermsTouched[g] = true;
          }}
          oninput={() => {
            settingsError = '';
            gradeTermsTouched[g] = true;
          }}
        />
      </label>
      <span>Now: <strong data-testid="setting-terms-{g}-current">{gradeTerms[g] ?? ''}</strong>{(gradeTerms[g] ?? '') === '' ? "the sheet's terms" : ''}</span>
    {/each}
    <label>
      Late percent
      <input
        data-testid="setting-late-pct"
        inputmode="decimal"
        placeholder="per 30 days overdue"
        bind:value={lateInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          lateTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          lateTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-late-pct-current">{latePct}</strong></span>
    <label>
      Policy date
      <input
        data-testid="setting-policy-date"
        placeholder="blank: the sheet's today"
        bind:value={policyInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          policyTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          policyTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-policy-date-current">{policyDate}</strong>{policyDate === '' ? "the sheet's today" : ''}</span>
    <label>
      Period numbering from
      <input
        data-testid="setting-period-numbering-from"
        placeholder="blank: off"
        bind:value={numberingInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          numberingTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          numberingTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-period-numbering-from-current">{numberingFrom}</strong>{numberingFrom === '' ? 'off' : ''}</span>
    <button type="submit" data-testid="settings-save" disabled={settingsSaving}>Save settings</button>
    {#if settingsError}<p data-testid="settings-error">{settingsError}</p>{/if}
  </form>

  <h3>Roles</h3>
  <form data-testid="role-form" onsubmit={saveRole}>
    <label>
      User
      <input data-testid="role-form-user" bind:value={roleUser} oninput={() => (roleError = '')} />
    </label>
    <label>
      Role
      <input data-testid="role-form-role" list="role-options" placeholder="clerk or steward" bind:value={roleValue} oninput={() => (roleError = '')} />
      <datalist id="role-options">
        {#each ROLES as r (r)}<option value={r}></option>{/each}
      </datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={roleSaving}>Set role</button>
    {#if roleError}<p data-testid="role-form-error">{roleError}</p>{/if}
  </form>

  <p>Anyone not listed is a clerk.</p>
  <ul data-testid="role-rows">
    {#each roles as r (r.user)}
      <li data-testid="role-row-{r.user}"><span>{r.user}</span>: <span data-testid="role-value">{r.role}</span></li>
    {/each}
  </ul>
</section>
