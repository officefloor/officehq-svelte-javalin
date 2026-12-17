<script lang="ts">
  import { people } from '../people.svelte';
  import { session } from '../session.svelte';
  import { settings } from '../settings.svelte';
  import { delegations, activeOn } from '../delegations.svelte';
  import { overdueClaims } from '../rates.svelte';
  import { statusCount } from '../totals';

  // The steward's dashboard: shown only to a user acting as a steward on the sheet's today — their
  // own role, or a delegation of the steward role holding the day. Under an as-of date the roles,
  // delegations and claims are those of the sheet as it stood then, and the day is the as-of date.
  let steward = $derived.by(() => {
    const user = session.user;
    if (user === null) return false;
    if (delegations.list.some((d) => d.user === user && activeOn(d, session.today))) return true;
    return settings.roles.some((r) => r.user === user && r.role === 'steward');
  });

  // The counts are over the sheet and all its descendants, each sheet on its own today. As of a
  // date, the server's descendant figures include this sheet's own (as it stood then).
  let own = $derived(session.asOf === null ? people.list : []);
  let tree = $derived(session.descendants);
  let pending = $derived(steward ? String(statusCount(own, 'PENDING') + (tree.statuses['PENDING'] ?? 0)) : '');
  let review = $derived(steward ? String(statusCount(own, 'REVIEW') + (tree.statuses['REVIEW'] ?? 0)) : '');
  let overdue = $derived(
    steward
      ? String(
          own.reduce((n, p) => n + overdueClaims(p, session.today).length, 0) +
            tree.members.reduce((n, m) => n + (m.overdueCount ?? 0), 0),
        )
      : '',
  );
</script>

<section data-testid="dashboard">
  <h3>Steward's dashboard</h3>
  <span>Pending <strong data-testid="dash-pending-count">{pending}</strong></span>
  <span>In review <strong data-testid="dash-review-count">{review}</strong></span>
  <span>Overdue <strong data-testid="dash-overdue-count">{overdue}</strong></span>
</section>
