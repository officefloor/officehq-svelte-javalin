// The signed-in user and the active sheet, shared across the app.
export const session = $state<{ user: string | null; sheet: string | null }>({ user: null, sheet: null });
