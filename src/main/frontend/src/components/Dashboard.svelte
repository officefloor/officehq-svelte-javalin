<script lang="ts">
  import { overdueCount, people, statusCount } from '../people.svelte';

  // A steward's dashboard over the sheet: its PENDING and REVIEW claims and its overdue claims that
  // count. Anyone not a steward (as of the date shown, when one is) sees the cells empty.
  const steward = $derived(people.role === 'steward');
  const pending = $derived(steward ? String(statusCount('PENDING')) : '');
  const review = $derived(steward ? String(statusCount('REVIEW')) : '');
  const overdue = $derived(steward ? String(overdueCount()) : '');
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
