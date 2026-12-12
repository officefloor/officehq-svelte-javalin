<script lang="ts">
  import { HttpError } from '../api/http';
  import { generatePlans } from '../state/plans.svelte';

  // How many claims the last generate made; cleared while the next one runs.
  let made = $state<number | null>(null);
  let error = $state('');
  // A generate waiting for its answer: another press meanwhile is ignored.
  let busy = false;

  async function generate(): Promise<void> {
    if (busy) return;
    made = null;
    error = '';
    busy = true;
    try {
      made = await generatePlans();
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      error = `Could not generate the plans' claims${title ? `: ${title}` : '.'}`;
    } finally {
      busy = false;
    }
  }
</script>

<section data-testid="plans">
  <h2>Plans</h2>
  <button type="button" data-testid="plan-generate" onclick={generate}>Generate plan claims</button>
  {#if made !== null}
    <span>Made <strong data-testid="plan-generated-count">{made}</strong></span>
  {/if}
  {#if error}<p data-testid="plan-generate-error" role="alert">{error}</p>{/if}
</section>
