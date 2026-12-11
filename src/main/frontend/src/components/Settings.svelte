<script lang="ts">
  import { onMount } from 'svelte';
  import { isPct } from '../api/rates';
  import { getSettings, isLimit, isPolicyDate, isTerms, isRole, saveSettings, setRole, type Role } from '../api/settings';
  import { GRADES, type Grade } from '../api/people';
  import { session } from '../session.svelte';

  // The sheet's settings: the clerk limit, the floor (the least a claim's live due can be) and the
  // terms (the days after its date by which a claim is due; a grade may have its own, else it uses
  // the sheet's), the late percent and the policy
  // date (how a claim's live figures round; blank for the sheet's today), the period numbering
  // from-date (blank: off; numbers opened claims within their period), the cap (the most a
  // person's due-total can be; blank: none) — the figures' ones shared through the session so
  // the figures follow them — and the role each user name has (clerk
  // unless set).
  // The parent re-mounts this for every sheet load, so they are re-read from the store each time.
  let { sheetId }: { sheetId: string } = $props();

  let clerkLimit = $state<string | null>(null);
  let roles = $state<Role[]>([]);
  let loadError = $state('');

  let limitInput = $state('');
  let floorInput = $state('');
  let termsInput = $state('');
  let lateInput = $state('');
  let policyInput = $state('');
  let numberingInput = $state('');
  let numberingFrom = $state('');
  // The grades' own terms as saved (a grade absent uses the sheet's terms), and as typed.
  let gradeTerms = $state<Partial<Record<Grade, number>>>({});
  let gradeTermsInput = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeTermsTyped = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  // The settings typed into since the last save: only those are saved.
  let limitTyped = $state(false);
  let floorTyped = $state(false);
  let termsTyped = $state(false);
  let lateTyped = $state(false);
  let policyTyped = $state(false);
  let numberingTyped = $state(false);
  let capInput = $state('');
  let capTyped = $state(false);
  // The setting field last focused: saved when none was typed into (clearing an already blank
  // field types nothing, yet is meant to save it).
  type SettingKey = 'limit' | 'floor' | 'terms' | 'late' | 'policy' | 'numbering' | 'cap' | `terms-${Grade}`;
  let lastFocused = $state<SettingKey>('limit');
  let settingsError = $state('');
  let savingSettings = $state(false);

  let roleUser = $state('');
  let roleName = $state('');
  let roleError = $state('');
  let savingRole = $state(false);

  onMount(async () => {
    try {
      const s = await getSettings(sheetId);
      clerkLimit = s.clerkLimit;
      roles = s.roles;
      limitInput = s.clerkLimit ?? '';
      floorInput = s.floor;
      session.floor = s.floor;
      termsInput = String(s.terms);
      session.terms = s.terms;
      lateInput = s.latePct;
      session.latePct = s.latePct;
      policyInput = s.policyDate;
      session.policyDate = s.policyDate;
      numberingInput = s.periodNumberingFrom;
      numberingFrom = s.periodNumberingFrom;
      capInput = s.cap;
      session.cap = s.cap;
      gradeTerms = s.gradeTerms;
      for (const g of GRADES) gradeTermsInput[g] = s.gradeTerms[g] === undefined ? '' : String(s.gradeTerms[g]);
    } catch {
      loadError = 'Could not load the settings.';
    }
  });

  async function saveLimit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingSettings) return; // a second submit before the first has answered
    settingsError = '';
    const text = limitInput.trim();
    const floor = floorInput.trim();
    const terms = termsInput.trim();
    const anyTyped = limitTyped || floorTyped || termsTyped || lateTyped || policyTyped || numberingTyped || capTyped
      || GRADES.some((g) => gradeTermsTyped[g]);
    const touched = (key: SettingKey): boolean => !anyTyped && lastFocused === key;
    const sendFloor = floorTyped || touched('floor');
    const sendTerms = termsTyped || touched('terms');
    const late = lateInput.trim();
    const sendLate = lateTyped || touched('late');
    const policy = policyInput.trim();
    const sendPolicy = policyTyped || touched('policy');
    const numbering = numberingInput.trim();
    const sendNumbering = numberingTyped || touched('numbering');
    const cap = capInput.trim();
    const sendCap = capTyped || touched('cap');
    const sendGrades = GRADES.filter((g) => gradeTermsTyped[g] || touched(`terms-${g}`));
    const sendLimit = limitTyped
      || (!sendFloor && !sendTerms && !sendLate && !sendPolicy && !sendNumbering && !sendCap && sendGrades.length === 0);
    if (sendLimit && text !== '' && !isLimit(text)) {
      settingsError = 'A clerk limit is an amount of 0.00 or more with at most two decimals, or blank.';
      return;
    }
    if (sendCap && cap !== '' && !isLimit(cap)) {
      settingsError = 'A cap is an amount of 0.00 or more with at most two decimals, or blank for none.';
      return;
    }
    if (sendFloor && !isLimit(floor)) {
      settingsError = 'A floor is an amount of 0.00 or more with at most two decimals.';
      return;
    }
    if (sendTerms && !isTerms(terms)) {
      settingsError = 'Terms are a whole number of days, 0 or more.';
      return;
    }
    for (const g of sendGrades) {
      const t = gradeTermsInput[g].trim();
      if (t !== '' && !isTerms(t)) {
        settingsError = `Terms of grade ${g} are a whole number of days, 0 or more, or blank for the sheet's terms.`;
        return;
      }
    }
    if (sendLate && !isPct(late)) {
      settingsError = 'A late percent is 0.00 or more with at most two decimals.';
      return;
    }
    if (sendPolicy && !isPolicyDate(policy)) {
      settingsError = "A policy date is YYYY-MM-DD, or blank for the sheet's today.";
      return;
    }
    if (sendNumbering && !isPolicyDate(numbering)) {
      settingsError = 'Period numbering from is YYYY-MM-DD, or blank for off.';
      return;
    }
    savingSettings = true;
    try {
      const s = await saveSettings(sheetId, {
        ...(sendLimit ? { clerkLimit: text } : {}),
        ...(sendFloor ? { floor } : {}),
        ...(sendTerms ? { terms } : {}),
        ...(sendLate ? { latePct: late } : {}),
        ...(sendPolicy ? { policyDate: policy } : {}),
        ...(sendNumbering ? { periodNumberingFrom: numbering } : {}),
        ...(sendCap ? { cap } : {}),
        ...(sendGrades.length > 0
          ? { gradeTerms: Object.fromEntries(sendGrades.map((g) => [g, gradeTermsInput[g].trim()])) }
          : {}),
      });
      clerkLimit = s.clerkLimit;
      session.floor = s.floor;
      session.terms = s.terms;
      session.latePct = s.latePct;
      session.policyDate = s.policyDate;
      numberingFrom = s.periodNumberingFrom;
      session.cap = s.cap;
      gradeTerms = s.gradeTerms;
      roles = s.roles;
      for (const g of sendGrades) gradeTermsTyped[g] = false;
      if (sendLimit) limitTyped = false;
      if (sendFloor) floorTyped = false;
      if (sendTerms) termsTyped = false;
      if (sendLate) lateTyped = false;
      if (sendPolicy) policyTyped = false;
      if (sendNumbering) numberingTyped = false;
      if (sendCap) capTyped = false;
    } catch {
      settingsError = 'Could not save the settings.';
    } finally {
      savingSettings = false;
    }
  }

  async function submitRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingRole) return;
    roleError = '';
    const user = roleUser.trim();
    const role = roleName.trim();
    if (user === '' || /\s/.test(user)) {
      roleError = 'Type a user name, without spaces.';
      return;
    }
    if (!isRole(role)) {
      roleError = 'A role is clerk or steward.';
      return;
    }
    savingRole = true;
    try {
      const saved = await setRole(sheetId, { user, role });
      const i = roles.findIndex((r) => r.user === saved.user);
      if (i >= 0) roles[i] = saved;
      else roles = [...roles, saved].sort((a, b) => a.user.localeCompare(b.user));
      roleUser = '';
      roleName = '';
    } catch {
      roleError = `Could not set the role of ${user}.`;
    } finally {
      savingRole = false;
    }
  }
</script>

<section data-testid="settings">
  <h3>Settings</h3>
  {#if loadError}
    <p role="alert" data-testid="settings-load-error">{loadError}</p>
  {/if}

  <form data-testid="settings-form" onsubmit={saveLimit}>
    <label>
      Clerk limit
      <input
        data-testid="setting-clerk-limit"
        inputmode="decimal"
        placeholder="no limit"
        bind:value={limitInput}
        onfocus={() => (lastFocused = 'limit')}
        oninput={() => {
          settingsError = '';
          limitTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-clerk-limit-current">{clerkLimit ?? ''}</strong></span>
    <label>
      Floor
      <input
        data-testid="setting-floor"
        inputmode="decimal"
        bind:value={floorInput}
        onfocus={() => (lastFocused = 'floor')}
        oninput={() => {
          settingsError = '';
          floorTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-floor-current">{session.floor}</strong></span>
    <label>
      Terms (days)
      <input
        data-testid="setting-terms"
        inputmode="numeric"
        bind:value={termsInput}
        onfocus={() => (lastFocused = 'terms')}
        oninput={() => {
          settingsError = '';
          termsTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-terms-current">{session.terms}</strong></span>
    {#each GRADES as g (g)}
      <label>
        Terms of grade {g} (days)
        <input
          data-testid="setting-terms-{g}"
          inputmode="numeric"
          placeholder="the sheet's terms"
          bind:value={gradeTermsInput[g]}
          onfocus={() => (lastFocused = `terms-${g}`)}
          oninput={() => {
            settingsError = '';
            gradeTermsTyped[g] = true;
          }}
        />
      </label>
      <span>In force: <strong data-testid="setting-terms-{g}-current">{gradeTerms[g] ?? session.terms}</strong></span>
    {/each}
    <label>
      Late percent
      <input
        data-testid="setting-late-pct"
        inputmode="decimal"
        bind:value={lateInput}
        onfocus={() => (lastFocused = 'late')}
        oninput={() => {
          settingsError = '';
          lateTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-late-pct-current">{session.latePct}</strong></span>
    <label>
      Policy date
      <input
        data-testid="setting-policy-date"
        placeholder="the sheet's today"
        bind:value={policyInput}
        onfocus={() => (lastFocused = 'policy')}
        oninput={() => {
          settingsError = '';
          policyTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-policy-date-current">{session.policyDate}</strong></span>
    <label>
      Period numbering from
      <input
        data-testid="setting-period-numbering-from"
        placeholder="off"
        bind:value={numberingInput}
        onfocus={() => (lastFocused = 'numbering')}
        oninput={() => {
          settingsError = '';
          numberingTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-period-numbering-from-current">{numberingFrom}</strong></span>
    <label>
      Cap
      <input
        data-testid="setting-cap"
        inputmode="decimal"
        placeholder="none"
        bind:value={capInput}
        onfocus={() => (lastFocused = 'cap')}
        oninput={() => {
          settingsError = '';
          capTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-cap-current">{session.cap}</strong></span>
    <button type="submit" data-testid="settings-save" disabled={savingSettings}>Save settings</button>
    {#if settingsError}
      <p role="alert" data-testid="settings-error">{settingsError}</p>
    {/if}
  </form>

  <h4>Roles</h4>
  <p>Anyone not listed is a clerk.</p>
  <form data-testid="role-form" onsubmit={submitRole}>
    <label>
      User
      <input data-testid="role-form-user" bind:value={roleUser} oninput={() => (roleError = '')} />
    </label>
    <label>
      Role
      <input data-testid="role-form-role" list="role-names" bind:value={roleName} oninput={() => (roleError = '')} />
      <datalist id="role-names">
        <option value="clerk"></option>
        <option value="steward"></option>
      </datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={savingRole}>Set role</button>
    {#if roleError}
      <p role="alert" data-testid="role-form-error">{roleError}</p>
    {/if}
  </form>

  <table data-testid="role-list">
    <thead>
      <tr><th>User</th><th>Role</th></tr>
    </thead>
    <tbody>
      {#each roles as r (r.user)}
        <tr data-testid="role-row-{r.user}">
          <td data-testid="role-user">{r.user}</td>
          <td data-testid="role-value">{r.role}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
