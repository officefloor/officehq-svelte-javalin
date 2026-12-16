<script lang="ts">
  import { overdueCount, people, statusCount } from '../people.svelte';

  // A steward's dashboard over the sheet and all its descendants: their PENDING and REVIEW claims
  // and their overdue claims that count. The descendants' counts are sent by the server; on a screen
  // showing the sheet as of a date they come with the sheet's own added in (withSelf), as the
  // consolidated figures do. Anyone not a steward (as of the date shown, when one is) sees the
  // cells empty.
  const steward = $derived(people.role === 'steward');
  const own = $derived(!people.descendants.withSelf);
  const tree = $derived(people.descendants.statusCounts ?? {});
  const pending = $derived(
    steward ? String((own ? statusCount('PENDING') : 0) + (tree['PENDING'] ?? 0)) : '',
  );
  const review = $derived(steward ? String((own ? statusCount('REVIEW') : 0) + (tree['REVIEW'] ?? 0)) : '');
  const overdue = $derived(
    steward ? String((own ? overdueCount() : 0) + (people.descendants.overdueCount ?? 0)) : '',
  );
</script>

<section data-testid="dashboard">
  <h2>Steward dashboard</h2>
  <table>
    <thead><tr><th>Pending</th><th>Review</th><th>Overdue</th></tr></thead>
    <tbody>
      <tr>
        <td data-testid="dash-pending-count">{pending}</td>
        <td data-testid="dash-review-count">{review}</td>
        <td data-testid="dash-overdue-count">{overdue}</td>
      </tr>
    </tbody>
  </table>
</section>
